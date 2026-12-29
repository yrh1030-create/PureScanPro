package com.purescan.pro

import java.io.File
import java.io.RandomAccessFile

/** 几个测试进程同时启动时，OpenCV 的解压目录会被彼此清掉；排队加载 */
object TestCv {
    fun load() {
        RandomAccessFile(File(System.getProperty("java.io.tmpdir"), "purescan-opencv.lock"), "rw").use { f ->
            f.channel.lock().use { nu.pattern.OpenCV.loadLocally() }
        }
    }
}
