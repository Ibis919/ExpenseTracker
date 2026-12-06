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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.ankio.ledger.BuildConfig
import org.json.JSONArray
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
    private val apkIdentityReader: ((File) -> ApkIdentity?)? = null,
) {
    data class Release(
        val versionName: String,
        val notes: String,
        val apkUrl: String,
        /** Tried in order when [apkUrl] fails to transfer, so a blocked mirror is not a dead end. */
        val fallbackApkUrls: List<String> = emptyList(),
    )

    sealed class Result {
        data class Newer(val release: Release) : Result()
        data class Latest(val versionName: String) : Result()
        data class Failed(val message: String) : Result()
    }

    /** The packaged build number, useful to show because the tag only names a version. */
    val localBuildNumber: Int get() = BuildConfig.VERSION_CODE

    /**
     * Asks every source at once and keeps the newest answer. api.github.com is not
     * reachable on many mainland connections, so the sources are redundant and running
     * them in parallel means a blocked one costs nothing but its own timeout.
     *
     * Bounded by [CHECK_TIMEOUT_MS] so a stalled socket cannot keep the sheet waiting:
     * the caller always gets an answer and the UI thread is never blocked.
     */
    suspend fun check(): Result {
        val releases = withTimeoutOrNull(CHECK_TIMEOUT_MS) {
            coroutineScope {
                val tagged = async { fetchTaggedRelease() }
                val api = async { fetchApiRelease() }
                val atom = async { fetchAtomRelease() }
                val mirrors = RELEASE_MIRRORS.map { url -> async { fetchMirrorRelease(url) } }
                (listOf(tagged, api, atom) + mirrors).mapNotNull { it.await() }
            }
        }
        if (releases.isNullOrEmpty()) return Result.Failed(OFFLINE_MESSAGE)
        // The API payload carries the release notes; a mirror answer only has the tag.
        val newest = releases.maxByOrNull { versionCode(it.versionName) } ?: return Result.Failed(OFFLINE_MESSAGE)
        if (!isNewer(versionCode(newest.versionName), versionCode(localVersionName))) {
            return Result.Latest(localVersionName)
        }
        return Result.Newer(newest)
    }

    /**
     * The accurate mirror path, in two steps: learn the newest published tag, then read
     * the config at an explicit `@v<tag>` path.
     *
     * The plain `@latest` / `@main` paths come from a pointer jsDelivr caches for hours —
     * measured still returning the previous release long after a new tag existed, which
     * is exactly how a user was told 0.14.11 was current when 0.14.13 had shipped.
     *
     * The version listing is *less* stale than that pointer but not instant either:
     * measured 30 s after a release it still named the previous tag. The release feed
     * ([fetchAtomRelease]) answered with the new tag within seconds, so it supplies the
     * tag and this path supplies the payload, whose explicit-tag URL was already serving
     * the new file at that moment.
     */
    private suspend fun fetchTaggedRelease(): Release? =
        newestPublishedTag()?.let { taggedRelease(it) }

    /**
     * The payload for one known tag, read at an explicit `@v<tag>` path. Measured
     * immediately after a release: the pointer refs still served the previous version
     * while this path already served the new one, so the tag name only has to come from
     * somewhere live.
     */
    private suspend fun taggedRelease(tag: String): Release? = try {
        val url = "$JSDELIVR_ROOT/Ibis919/ExpenseTracker@v$tag/update-personal.json"
        val body = request(url, MIRROR_READ_TIMEOUT_MS) { conn ->
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
        // Trust the payload's own version, but never let it claim something older than the
        // tag that produced it: the tag is what the release page actually published.
        parseMirror(body)?.let { release ->
            if (versionCode(release.versionName) >= versionCode(tag)) release
            else release.copy(versionName = tag)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    /**
     * The release feed on github.com itself. It needs neither the API host nor a CDN, so
     * it covers the case where both of those are blocked but the releases page still
     * opens. It names the tag and nothing else, so the note is empty and the APK URL is
     * built from the same naming rule the release assets use.
     */
    private suspend fun fetchAtomRelease(): Release? = try {
        val body = request(RELEASES_ATOM, MIRROR_READ_TIMEOUT_MS) { conn ->
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
        val newest = pickNewestTag(body) ?: return null
        // The feed answers within seconds of a release, unlike the CDN listings, so it is
        // the freshest source for the tag. Fill in the notes and asset from the explicit
        // tag path when that is reachable, and fall back to the asset naming rule if not.
        taggedRelease(newest) ?: Release(newest, "", githubAssetUrl(newest), emptyList())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    /** The highest published tag, read from the live version listing. */
    private suspend fun newestPublishedTag(): String? {
        val body = request("$JSDELIVR_DATA/Ibis919/ExpenseTracker", MIRROR_READ_TIMEOUT_MS) { conn ->
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
        return pickNewestTag(body)
    }

    /** One mirror payload: a tag, notes and an absolute APK URL. Any failure is simply absent. */
    private suspend fun fetchMirrorRelease(url: String): Release? = try {
        val body = request(url, MIRROR_READ_TIMEOUT_MS) { conn ->
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
        parseMirror(body)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    /** The GitHub API payload, or null for any transport failure. */
    private suspend fun fetchApiRelease(): Release? = try {
        val body = request(LATEST_RELEASE_API, CHECK_READ_TIMEOUT_MS) { conn ->
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
        (parseRelease(body, localVersionName) as? Result.Newer)?.release
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Timeout, DNS failure, airplane mode, an HTTP error or a malformed body.
        null
    }

    data class ApkIdentity(val packageName: String, val versionName: String?)

    private fun inspectApk(file: File): ApkIdentity? {
        apkIdentityReader?.let { return it(file) }
        val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0) ?: return null
        return ApkIdentity(info.packageName, info.versionName)
    }

    internal fun isValidApk(file: File, targetVersion: String): Boolean =
        file.isFile && file.length() > 0 && matchesTargetApk(
            inspectApk(file),
            targetVersion,
            context.packageName,
        )

    /**
     * Downloads into a release-specific cache path. A partial transfer is only promoted
     * after its embedded package and version match the release metadata.
     */
    suspend fun download(release: Release, onProgress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        require(VERSION_TAG.matches(release.versionName)) { "更新版本号无效，请重新检查更新" }
        val candidates = (listOf(release.apkUrl) + release.fallbackApkUrls).distinct()
        var lastError: Throwable? = null
        for ((index, url) in candidates.withIndex()) {
            try {
                return@withContext fetchApk(url, release.versionName, onProgress)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                lastError = error
                if (index == candidates.lastIndex) throw error
                onProgress(0)
            }
        }
        throw lastError ?: IllegalStateException("下载失败，请重试")
    }

    /** One transfer into a version-bound temp file, promoted only after validation. */
    private suspend fun fetchApk(url: String, version: String, onProgress: (Int) -> Unit): File {
        val dir = File(context.cacheDir, UPDATE_DIRECTORY).apply { mkdirs() }
        val target = apkFile(dir, version)
        val partial = File(dir, "${target.name}.part")
        partial.delete()
        return try {
            request(url, DOWNLOAD_READ_TIMEOUT_MS) { conn ->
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
                            // 100 means the file is complete, so it is only reported once the
                            // temp file has been finalised. Showing it here made a transfer
                            // that had actually finished look stuck: the loop was still
                            // waiting for the stream to end, and a keep-alive response that
                            // never closes held it until the read timeout.
                            if (declared > 0) {
                                onProgress((written * 100 / declared).toInt().coerceIn(0, 99))
                                // Content-Length is authoritative for our own asset, so stop
                                // reading instead of waiting for an EOF that may never come.
                                if (written >= declared) break
                            }
                        }
                    }
                }
                if (written <= 0L) throw IllegalStateException("下载内容为空")
                if (declared > 0 && written != declared) throw IllegalStateException("下载不完整，请重试")
            }
            if (partial.length() <= 0L) {
                throw IllegalStateException("安装包为空，请重试")
            }
            if (!isValidApk(partial, version)) {
                throw IllegalStateException("安装包版本与更新信息不符，请重新下载")
            }
            if (!partial.renameTo(target)) {
                target.delete()
                if (!partial.renameTo(target)) throw IllegalStateException("无法保存安装包，请重试")
            }
            onProgress(100)
            target
        } catch (error: Throwable) {
            partial.delete()
            throw error
        }
    }

    /** A completed APK only counts for the release whose embedded version it matches. */
    fun downloadedApk(targetVersion: String): File? = findCachedApk(
        File(context.cacheDir, UPDATE_DIRECTORY),
        targetVersion,
        ::inspectApk,
        context.packageName,
    )

    /** Drops interrupted transfers only. A finished download survives the settings round trip. */
    fun clearPartialDownloads() {
        File(context.cacheDir, UPDATE_DIRECTORY).listFiles()?.forEach { file ->
            if (file.name.endsWith(".part")) file.delete()
        }
    }

    fun canInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    /**
     * Where to send the user to grant 「安装未知应用」. The per-app page is not present on
     * every vendor ROM (MIUI/HyperOS in particular), and an intent that cannot resolve
     * throws, which used to leave the sheet on a download-looking state with no visible
     * next step. The caller tries these in order.
     */
    fun installPermissionIntents(): List<Intent> = listOf(
        Intent(
            android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ),
        Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES),
        Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")),
    )

    fun installPermissionIntent(): Intent = installPermissionIntents().first()

    /** Opens only an APK whose embedded identity still matches the checked release. */
    fun install(apk: File, targetVersion: String) {
        require(isValidApk(apk, targetVersion)) { "安装包版本与更新信息不符，请重新下载" }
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
        private const val RELEASES_BASE = "https://github.com/Ibis919/ExpenseTracker/releases/download"
        private const val APK_ASSET_PREFIX = "JiYiBi-"
        /** Serves immutable files for an explicit tag; only pointer refs are cached. */
        private const val JSDELIVR_ROOT = "https://cdn.jsdelivr.net/gh"
        /** Live package metadata; answers per request, so new tags appear immediately. */
        private const val JSDELIVR_DATA = "https://data.jsdelivr.com/v1/packages/gh"
        private const val RELEASES_ATOM = "https://github.com/Ibis919/ExpenseTracker/releases.atom"
        /** `tag:github.com,2008:Repository/<id>/v0.14.12` */
        private val ATOM_TAG = Regex("/v(\\d+\\.\\d+\\.\\d+)</id>")

        /**
         * The three jsDelivr entry points this project has used since 0.9.1, resolved at
         * `@latest` rather than a branch: a branch ref is cached for many hours, and was
         * measured still serving the previous release long after a new one shipped.
         * `@latest` tracks the newest release tag and is the fresher of the two.
         *
         * It is not instant, though. Measured after publishing a release, `@latest` still
         * answered with the previous version nine minutes later, while an explicit
         * `@<tag>` path answered immediately. So these mirrors are a fallback for a
         * connection that cannot reach api.github.com at all — not a freshness guarantee.
         * The API is asked in the same race and wins whenever it is reachable.
         *
         * This reads `update-personal.json`, not `update.json`: the latter is the update
         * channel of the older `com.ibis.expense` package and still points at 0.13.0, so
         * serving it here would offer a build this app cannot install over itself.
         */
        internal val RELEASE_MIRRORS = listOf(
            "https://cdn.jsdelivr.net/gh/Ibis919/ExpenseTracker@latest/update-personal.json",
            "https://fastly.jsdelivr.net/gh/Ibis919/ExpenseTracker@latest/update-personal.json",
            "https://gcore.jsdelivr.net/gh/Ibis919/ExpenseTracker@latest/update-personal.json",
        )

        /** Shown for a timeout, no connectivity or any other failed request. */
        const val OFFLINE_MESSAGE = "网络不可用，可稍后重试"

        private const val UPDATE_DIRECTORY = "updates"
        private const val APK_PREFIX = "update-"
        private const val APK_SUFFIX = ".apk"
        private const val NOTES_LIMIT = 600
        private const val BUFFER_SIZE = 8192
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val CHECK_READ_TIMEOUT_MS = 8_000
        /** A mirror that has not answered by now is treated as blocked; others may still win. */
        private const val MIRROR_READ_TIMEOUT_MS = 4_000
        private const val CHECK_TIMEOUT_MS = 8_000L
        private const val DOWNLOAD_READ_TIMEOUT_MS = 30_000
        private val USER_AGENT = "JiYiBi-Android/${BuildConfig.VERSION_NAME}"
        private const val GITHUB_ACCEPT = "application/vnd.github+json"

        internal fun apkFile(directory: File, version: String): File {
            require(VERSION_TAG.matches(version)) { "更新版本号无效" }
            return File(directory, "$APK_PREFIX$version$APK_SUFFIX")
        }

        internal fun matchesTargetApk(identity: ApkIdentity?, targetVersion: String, packageName: String): Boolean =
            VERSION_TAG.matches(targetVersion) && identity != null && identity.packageName == packageName && identity.versionName == targetVersion

        internal fun findCachedApk(
            directory: File,
            targetVersion: String,
            inspect: (File) -> ApkIdentity?,
            packageName: String,
        ): File? {
            if (!VERSION_TAG.matches(targetVersion)) return null
            val candidate = apkFile(directory, targetVersion)
            return candidate.takeIf { it.isFile && it.length() > 0 && matchesTargetApk(inspect(it), targetVersion, packageName) }
        }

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

        /**
         * The highest version tag in either a jsDelivr version listing or a release feed.
         * Both routes only name tags, so this picks by [versionCode] rather than trusting
         * the order they arrived in, and ignores anything that is not a version.
         */
        internal fun pickNewestTag(body: String): String? {
            val listed = runCatching {
                val versions = JSONObject(body).getJSONArray("versions")
                (0 until versions.length()).mapNotNull {
                    runCatching { versions.getJSONObject(it).optString("version").trim() }.getOrNull()
                }
            }.getOrNull().orEmpty()
            val feed = ATOM_TAG.findAll(body).mapNotNull { it.groupValues.getOrNull(1) }.toList()
            return (listed + feed).filter { VERSION_TAG.matches(it) }.maxByOrNull { versionCode(it) }
        }

        /**
         * A mirror payload is the small JSON checked into this repo:
         * `{"version":"0.14.8","notes":"…","apkUrl":"https://…/JiYiBi-0.14.8-arm64.apk"}`.
         * It names one asset, so the GitHub API answer is always kept as the fallback.
         */
        internal fun parseMirror(json: String): Release? {
            val body = runCatching { JSONObject(json) }.getOrNull() ?: return null
            val version = body.optString("version").trim().removePrefix("v")
            if (!VERSION_TAG.matches(version)) return null
            val url = body.optString("apkUrl").trim()
            if (!url.startsWith("https://")) return null
            return Release(
                versionName = version,
                notes = body.optString("notes").trim().take(NOTES_LIMIT),
                apkUrl = url,
                fallbackApkUrls = listOf(githubAssetUrl(version)),
            )
        }

        /** The release asset this app would install, by the same naming rule as [pickApk]. */
        internal fun githubAssetUrl(version: String): String =
            "$RELEASES_BASE/v$version/${APK_ASSET_PREFIX}$version-arm64.apk"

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
