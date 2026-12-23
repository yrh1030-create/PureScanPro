package com.purescan.pro.cloud

import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 云端存储提供者 */
interface CloudProvider {
    /** 存入数据库的 provider 标识 */
    val id: String
    val label: String

    /**
     * 上传文件。
     * @param dirs 远端目录层级，如 ["全能纯净扫", "合同"]
     * @param oldRef 该文档上次上传得到的远端引用（可为空），实现方自行决定覆盖 / 删除旧文件
     * @return 新的远端引用
     */
    suspend fun upload(local: File, dirs: List<String>, fileName: String, oldRef: String?, oldName: String?): String

    /** 测试连接，成功返回描述（如账号昵称），失败抛异常 */
    suspend fun test(): String
}

class CloudException(msg: String, val authError: Boolean = false) : IOException(msg)

object Http {
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(300, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
