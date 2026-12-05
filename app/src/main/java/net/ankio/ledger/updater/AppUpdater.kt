package net.ankio.ledger.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.ankio.ledger.BuildConfig
import org.json.JSONObject

/**
 * The only network access in this app, and only when the user presses 「检查更新」.
 * Nothing here runs at startup, in the background or on a timer: [check] and
 * [download] are called from the about page and nowhere else.
 *
 * Requests carry the app's own name and version and nothing else — no ledger
 * data, no account information, no device identifier.
 */
class AppUpdater(
    private val context: Context,
    private val localVersionName: String = BuildConfig.VERSION_NAME,
) {
    data class Release(val versionName: String, val notes: String, val apkUrl: String)

    sealed class Result {
        data class Newer(val release: Release) : Result()
        data class Latest(val versionName: String) : Result()
        data class Failed(val message: String) : Result()
    }

    /** The packaged build number, useful to show because the tag only names a version. */
    val localBuildNumber: Int get() = BuildConfig.VERSION_CODE

    /**
     * Bounded by [CHECK_TIMEOUT_MS] so a stalled socket cannot keep the sheet waiting:
     * the caller always gets an answer and the UI thread is never blocked.
     */
    suspend fun check(): Result {
        val body = withTimeoutOrNull(CHECK_TIMEOUT_MS) { fetchReleaseJson() }
        return if (body == null) Result.Failed(OFFLINE_MESSAGE) else parseRelease(body, localVersionName)
    }

    /** The API payload, or null for any transport failure. */
    private suspend fun fetchReleaseJson(): String? = try {
        request(LATEST_RELEASE_API, CHECK_READ_TIMEOUT_MS) { conn ->
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Timeout, DNS failure, airplane mode, an HTTP error or a malformed body.
        null
    }

    /**
     * Downloads into cache/updates, leaving nothing behind on failure or cancellation.
     * Returns only a completed file whose byte count matches the declared length.
     */
    suspend fun download(release: Release, onProgress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, UPDATE_DIRECTORY).apply { mkdirs() }
        val target = File(dir, APK_NAME)
        val partial = File(dir, "$APK_NAME.part")
        partial.delete()
        target.delete()
        try {
            request(release.apkUrl, DOWNLOAD_READ_TIMEOUT_MS) { conn ->
                val declared = conn.contentLengthLong
                var written = 0L
                conn.inputStream.use { input ->
                    partial.outputStream().use { output ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            // Cancelling the sheet must stop the transfer, not finish it.
                            currentCoroutineContext().ensureActive()
                            output.write(buffer, 0, count)
                            written += count
                            if (declared > 0) {
                                onProgress((written * 100 / declared).toInt().coerceIn(0, 100))
                            }
                        }
                    }
                }
                if (written <= 0L) throw IllegalStateException("下载内容为空")
                if (declared > 0 && written != declared) throw IllegalStateException("下载不完整，请重试")
            }
            if (!partial.renameTo(target)) {
                partial.copyTo(target, overwrite = true)
                partial.delete()
            }
            if (target.length() <= 0L) {
                target.delete()
                throw IllegalStateException("安装包为空，请重试")
            }
            onProgress(100)
            target
        } catch (error: Throwable) {
            partial.delete()
            target.delete()
            throw error
        }
    }

    /** A previously completed download, so returning from the system settings can install it. */
    fun downloadedApk(): File? = File(File(context.cacheDir, UPDATE_DIRECTORY), APK_NAME)
        .takeIf { it.isFile && it.length() > 0 }

    /** Drops interrupted transfers only. A finished download survives the settings round trip. */
    fun clearPartialDownloads() {
        File(context.cacheDir, UPDATE_DIRECTORY).listFiles()?.forEach { file ->
            if (file.name.endsWith(".part")) file.delete()
        }
    }

    fun canInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    fun installPermissionIntent(): Intent = Intent(
        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        Uri.parse("package:${context.packageName}"),
    )

    /** Opens the installer through the provider that exposes only cache/updates. */
    fun install(apk: File) {
        require(apk.isFile && apk.length() > 0) { "安装包不完整，请重新下载" }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
    }

    /**
     * One HTTP GET with fixed headers and timeouts. A cancelled caller closes the
     * socket, so an abandoned check or download cannot keep a connection alive.
     */
    private suspend fun <T> request(
        url: String,
        readTimeoutMs: Int,
        block: suspend (HttpURLConnection) -> T,
    ): T = withContext(Dispatchers.IO) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            this.readTimeout = readTimeoutMs
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", GITHUB_ACCEPT)
        }
        val watcher = currentCoroutineContext()[Job]?.invokeOnCompletion {
            runCatching { connection.disconnect() }
        }
        try {
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) throw IllegalStateException("HTTP $status")
            block(connection)
        } finally {
            watcher?.dispose()
            runCatching { connection.disconnect() }
        }
    }

    companion object {
        const val LATEST_RELEASE_API = "https://api.github.com/repos/Ibis919/ExpenseTracker/releases/latest"
        const val RELEASES_PAGE = "https://github.com/Ibis919/ExpenseTracker/releases/latest"

        /** Shown for a timeout, no connectivity or any other failed request. */
        const val OFFLINE_MESSAGE = "网络不可用，可稍后重试"

        private const val UPDATE_DIRECTORY = "updates"
        private const val APK_NAME = "update.apk"
        private const val NOTES_LIMIT = 600
        private const val BUFFER_SIZE = 8192
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val CHECK_READ_TIMEOUT_MS = 8_000
        private const val CHECK_TIMEOUT_MS = 8_000L
        private const val DOWNLOAD_READ_TIMEOUT_MS = 30_000
        private val USER_AGENT = "JiYiBi-Android/${BuildConfig.VERSION_NAME}"
        private const val GITHUB_ACCEPT = "application/vnd.github+json"

        /** Strict three numeric segments; a `-beta` style suffix may follow. */
        private val VERSION_TAG = Regex("""^\d+\.\d+\.\d+(?:[-+].*)?$""")

        /** This app ships arm64 first; GitHub release assets are named JiYiBi-<version>-arm64.apk. */
        private val PREFERRED_APK = Regex("""^JiYiBi-.+-arm64\.apk$""", RegexOption.IGNORE_CASE)

        /**
         * Three-segment numeric ordering, on the same scale as [BuildConfig.VERSION_NAME].
         *
         * `BuildConfig.VERSION_CODE` (a monotonic build counter, e.g. 38 for 0.14.4) is a
         * different scale from a GitHub tag, so comparing the two directly would report
         * every release as newer. The packaged counter is therefore shown to the user but
         * never used as a comparison operand.
         */
        internal fun versionCode(version: String): Int {
            val parts = version.trim().removePrefix("v").split('.', '-', '+')
            val numbers = IntArray(3) { index -> parts.getOrNull(index)?.toIntOrNull() ?: 0 }
            return numbers[0] * 10_000 + numbers[1] * 100 + numbers[2]
        }

        /**
         * Pure decision: tag name, notes and the installable asset from one API payload.
         * Kept free of I/O so the version ordering and asset choice stay testable offline.
         */
        internal fun parseRelease(json: String, localVersion: String): Result {
            val release = runCatching { JSONObject(json) }.getOrNull()
                ?: return Result.Failed("更新信息无法解析，可稍后重试")
            val tag = release.optString("tag_name").trim().removePrefix("v")
            if (!VERSION_TAG.matches(tag)) return Result.Failed("更新信息缺少版本号，可稍后重试")
            val apk = pickApk(release)
                ?: return Result.Failed("这个版本没有提供安装包，请到发布页手动下载")
            // Only a strictly newer three-segment version counts; equal or older is current.
            if (!isNewer(versionCode(tag), versionCode(localVersion))) return Result.Latest(localVersion)
            return Result.Newer(Release(tag, release.optString("body").trim().take(NOTES_LIMIT), apk))
        }

        internal fun isNewer(remoteCode: Int, localCode: Int): Boolean = remoteCode > localCode

        /** The arm64 build for this ABI, else any `.apk` asset; null when the release has none. */
        internal fun pickApk(release: JSONObject): String? {
            val assets = release.optJSONArray("assets") ?: return null
            val candidates = (0 until assets.length()).mapNotNull { index ->
                val asset = assets.optJSONObject(index) ?: return@mapNotNull null
                val name = asset.optString("name").trim()
                val url = asset.optString("browser_download_url").trim()
                if (name.isEmpty() || url.isEmpty() || !name.endsWith(".apk", ignoreCase = true)) null
                else name to url
            }
            return (candidates.firstOrNull { PREFERRED_APK.matches(it.first) }
                ?: candidates.firstOrNull { it.first.contains("arm64", ignoreCase = true) }
                ?: candidates.firstOrNull())?.second
        }
    }
}
