package com.purescan.pro.utils

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import java.nio.FloatBuffer

/**
 * UVDoc 曲面还原模型（离线运行）：看一张纸的照片，直接给出“纸面上每个位置在照片的哪里”。
 * 纸下压着东西鼓包、揉皱、多方向弯曲都能处理。
 * 模型来自 PaddlePaddle/UVDoc_onnx（Apache-2.0），只截取到输出变形网格为止，见 THIRD_PARTY.md。
 */
class UvDocModel(private val load: () -> ByteArray) {

    private var session: OrtSession? = null
    private var broken = false

    /** 输入 RGB、0..1、按通道排列；输出 [2][45*31]，分别是横、纵坐标（-1..1） */
    @Synchronized
    fun predict(chw: FloatArray): Array<FloatArray>? {
        if (broken) return null
        return try {
            val env = OrtEnvironment.getEnvironment()
            val s = session ?: env.createSession(load(), OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
            }).also { session = it }
            OnnxTensor.createTensor(env, FloatBuffer.wrap(chw), longArrayOf(1, 3, IN_H.toLong(), IN_W.toLong())).use { t ->
                s.run(mapOf(s.inputNames.first() to t)).use { r ->
                    val buf = (r[0] as OnnxTensor).floatBuffer
                    val n = GRID_W * GRID_H
                    Array(2) { FloatArray(n).also { a -> buf.get(a) } }
                }
            }
        } catch (oom: OutOfMemoryError) {
            Log.w(TAG, "内存不足，这一页不用模型", oom)
            release()
            null
        } catch (t: Throwable) {
            Log.e(TAG, "模型不可用，改用几何算法", t)
            broken = true
            null
        }
    }

    /** 打开相机时先在后台加载好，拍第一页就不用等 */
    fun warmUp() {
        predict(FloatArray(3 * IN_W * IN_H) { 0.8f })
    }

    /** 系统内存紧张或长时间不用时释放（约 100MB），下次用到会重新加载 */
    @Synchronized
    fun release() {
        runCatching { session?.close() }
        session = null
    }

    companion object {
        private const val TAG = "UvDocModel"
        const val IN_W = 488
        const val IN_H = 712
        const val GRID_W = 31
        const val GRID_H = 45

        fun fromAssets(context: Context): UvDocModel {
            val app = context.applicationContext
            return UvDocModel { app.assets.open("uvdoc_grid.onnx").use { it.readBytes() } }
        }
    }
}
