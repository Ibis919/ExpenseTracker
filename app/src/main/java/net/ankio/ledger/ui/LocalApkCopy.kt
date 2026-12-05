package net.ankio.ledger.ui

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest

internal fun installedApk(publicPath: String?, path: String?, splits: Array<String>?): File {
    if (!splits.isNullOrEmpty()) throw IOException("拆分 APK 不能单独保存")
    return sequenceOf(publicPath, path).filterNotNull().filter { it.isNotBlank() }.map(::File)
        .firstOrNull { it.isFile && it.canRead() && it.length() > 0 }
        ?: throw IOException("找不到可读取的安装包")
}

internal fun copyVerifiedApk(source: File, openTarget: () -> OutputStream?, readTarget: () -> InputStream?) {
    val length = source.length()
    if (length <= 0) throw IOException("安装包为空")
    val original = MessageDigest.getInstance("SHA-256")
    val copied = DigestInputStream(source.inputStream(), original).use { input ->
        (openTarget() ?: throw IOException("无法写入文档")).use { input.copyTo(it) }
    }
    if (copied != length) throw IOException("源文件读取不完整")
    val saved = MessageDigest.getInstance("SHA-256")
    var size = 0L
    (readTarget() ?: throw IOException("无法回读文档")).use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (size <= length) {
            val n = input.read(buffer)
            if (n < 0) break
            if (n == 0) throw IOException("目标文档读取失败")
            saved.update(buffer, 0, n)
            size += n
        }
    }
    if (size != length || !original.digest().contentEquals(saved.digest())) throw IOException("目标安装包校验失败")
}
