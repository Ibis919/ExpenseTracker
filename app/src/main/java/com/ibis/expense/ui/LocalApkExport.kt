package com.ibis.expense.ui

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal fun localApkSource(publicPath: String?, path: String?, splits: Array<String>?): File {
    if (!splits.isNullOrEmpty()) {
        throw IOException("当前安装的是拆分 APK，单独的 base.apk 不完整，不能用于换机安装。")
    }
    return sequenceOf(publicPath, path).filterNotNull().filter { it.isNotBlank() }.map(::File)
        .firstOrNull { it.isFile && it.canRead() && it.length() > 0 }
        ?: throw IOException("找不到可读取的已安装 APK。")
}

internal fun copyLocalApk(source: File, openTarget: () -> OutputStream?, readTarget: () -> InputStream?) {
    val expected = source.length()
    if (expected <= 0) throw IOException("源 APK 为空或不可读。")
    val sourceHash = java.security.MessageDigest.getInstance("SHA-256")
    val copied = java.security.DigestInputStream(source.inputStream(), sourceHash).use { input ->
        val target = openTarget() ?: throw IOException("无法写入目标文档。")
        target.use { input.copyTo(it) }
    }
    if (copied != expected) throw IOException("未能完整读取源 APK。")
    // A document provider can truncate or corrupt a write without throwing. Reopen after close.
    val savedHash = java.security.MessageDigest.getInstance("SHA-256")
    val saved = readTarget()?.use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var size = 0L
        while (size <= expected) {
            val n = input.read(buffer)
            if (n < 0) break
            if (n == 0) throw IOException("无法读取刚刚保存的 APK。")
            savedHash.update(buffer, 0, n)
            size += n
        }
        size
    }
    if (saved != expected || !sourceHash.digest().contentEquals(savedHash.digest())) {
        throw IOException("导出的 APK 与当前安装包不一致。")
    }
}
