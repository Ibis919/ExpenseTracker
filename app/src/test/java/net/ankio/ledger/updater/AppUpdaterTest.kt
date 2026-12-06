package net.ankio.ledger.updater

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** org.json is a stub on the plain JVM, so the parsing cases run under Robolectric. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class AppUpdaterTest {
    private fun release(
        tag: String,
        assets: String = """{"name":"JiYiBi-$tag-arm64.apk","browser_download_url":"https://example/$tag-arm64.apk"}""",
        body: String = "notes for $tag",
    ) = """{"tag_name":"v$tag","body":"$body","assets":[$assets]}"""

    @Test fun newerEqualAndOlderVersionsAreOrderedNumerically() {
        assertTrue(AppUpdater.isNewer(AppUpdater.versionCode("0.14.4"), AppUpdater.versionCode("0.14.3")))
        assertFalse(AppUpdater.isNewer(AppUpdater.versionCode("0.14.3"), AppUpdater.versionCode("0.14.3")))
        assertFalse(AppUpdater.isNewer(AppUpdater.versionCode("0.14.2"), AppUpdater.versionCode("0.14.3")))
        assertTrue(AppUpdater.isNewer(AppUpdater.versionCode("1.0.0"), AppUpdater.versionCode("0.99.9")))
        // A tag prefix or a pre-release suffix must not change the numeric ordering.
        assertEquals(AppUpdater.versionCode("0.14.4"), AppUpdater.versionCode("v0.14.4"))
        assertEquals(AppUpdater.versionCode("0.14.4"), AppUpdater.versionCode("0.14.4-beta"))
    }

    @Test fun newerReleaseOnTheApiIsReportedWithNotesAndDownloadUrl() {
        val result = AppUpdater.parseRelease(release("0.14.4", body = "新增手动检查更新"), "0.14.3")
        assertTrue("$result", result is AppUpdater.Result.Newer)
        val found = (result as AppUpdater.Result.Newer).release
        assertEquals("0.14.4", found.versionName)
        assertEquals("新增手动检查更新", found.notes)
        assertEquals("https://example/0.14.4-arm64.apk", found.apkUrl)
    }

    @Test fun theSameOrAnOlderReleaseStaysCurrent() {
        for (tag in listOf("0.14.3", "0.14.2")) {
            val result = AppUpdater.parseRelease(release(tag), "0.14.3")
            assertTrue("$tag => $result", result is AppUpdater.Result.Latest)
            assertEquals("0.14.3", (result as AppUpdater.Result.Latest).versionName)
        }
    }

    @Test fun theArm64AssetWinsWhenSeveralAreAttached() {
        val json = JSONObject(
            """{"assets":[
                {"name":"JiYiBi-0.14.4-source.zip","browser_download_url":"https://example/source.zip"},
                {"name":"JiYiBi-0.14.4-x86_64.apk","browser_download_url":"https://example/x86.apk"},
                {"name":"JiYiBi-0.14.4-arm64.apk","browser_download_url":"https://example/arm64.apk"}
            ]}""",
        )
        assertEquals("https://example/arm64.apk", AppUpdater.pickApk(json))
    }

    @Test fun anyApkIsTheFallbackAndAMissingAssetFailsWithoutCrashing() {
        val onlyOtherAbi = JSONObject(
            """{"assets":[{"name":"other.apk","browser_download_url":"https://example/other.apk"}]}""",
        )
        assertEquals("https://example/other.apk", AppUpdater.pickApk(onlyOtherAbi))
        assertNull(AppUpdater.pickApk(JSONObject("""{"assets":[{"name":"notes.txt","browser_download_url":"https://x/y"}]}""")))
        assertNull(AppUpdater.pickApk(JSONObject("""{}""")))

        // A release whose only assets are not installable must report a failure, not throw.
        val noApk = AppUpdater.parseRelease(
            """{"tag_name":"v0.14.4","body":"x","assets":[{"name":"source.zip","browser_download_url":"https://example/s.zip"}]}""",
            "0.14.3",
        )
        assertTrue("$noApk", noApk is AppUpdater.Result.Failed)
        assertTrue((noApk as AppUpdater.Result.Failed).message.contains("安装包"))
    }

    @Test fun missingVersionOrBrokenJsonFailsGracefully() {
        for (payload in listOf("""{"body":"x","assets":[]}""", """{"tag_name":"nightly","assets":[]}""", "not json", "")) {
            val result = AppUpdater.parseRelease(payload, "0.14.3")
            assertTrue("$payload => $result", result is AppUpdater.Result.Failed)
        }
    }

    /** The mirror file is the one jsDelivr serves; it must yield a usable release. */
    @Test fun mirrorPayloadCarriesTheVersionNotesAndAsset() {
        val found = AppUpdater.parseMirror(
            """{"version":"0.14.8","notes":"移除报销","apkUrl":"https://cdn.example/JiYiBi-0.14.8-arm64.apk"}""",
        )!!
        assertEquals("0.14.8", found.versionName)
        assertEquals("移除报销", found.notes)
        assertEquals("https://cdn.example/JiYiBi-0.14.8-arm64.apk", found.apkUrl)
        // The GitHub asset is kept so a mirror that answers the check but not the
        // transfer still installs without sending the user to a browser.
        assertEquals(
            listOf("https://github.com/Ibis919/ExpenseTracker/releases/download/v0.14.8/JiYiBi-0.14.8-arm64.apk"),
            found.fallbackApkUrls,
        )
    }

    @Test fun unusableMirrorPayloadsAreIgnoredRatherThanFatal() {
        for (payload in listOf(
            """{"version":"nightly","apkUrl":"https://cdn.example/a.apk"}""",
            """{"version":"0.14.8"}""",
            """{"version":"0.14.8","apkUrl":"http://insecure.example/a.apk"}""",
            """{"notes":"no version","apkUrl":"https://cdn.example/a.apk"}""",
            "not json",
            "",
        )) {
            assertNull(payload, AppUpdater.parseMirror(payload))
        }
    }

    /**
     * The tag list is the live one; picking the newest must be numeric, not the order the
     * API happens to return, and a tag that is not a version must be skipped.
     */
    @Test fun theNewestPublishedTagIsChosenNumerically() {
        val listing = """{"type":"gh","versions":[
            {"version":"0.14.9"},{"version":"0.14.12"},{"version":"0.14.10"},
            {"version":"0.14.11"},{"version":"nightly"},{"version":"0.14.8"}
        ]}"""
        assertEquals("0.14.12", AppUpdater.pickNewestTag(listing))
        assertNull(AppUpdater.pickNewestTag("""{"versions":[]}"""))
        assertNull(AppUpdater.pickNewestTag("""{"versions":[{"version":"nightly"}]}"""))
        assertNull(AppUpdater.pickNewestTag("not json"))
    }

    /** The release feed names each tag in its entry id; that is the third route. */
    @Test fun theReleaseFeedTagIsReadFromTheEntryId() {
        val feed = """
            <feed>
              <id>tag:github.com,2008:https://github.com/Ibis919/ExpenseTracker/releases</id>
              <title>Release notes from ExpenseTracker</title>
              <entry><id>tag:github.com,2008:Repository/1355486039/v0.14.12</id><title>v0.14.12</title></entry>
              <entry><id>tag:github.com,2008:Repository/1355486039/v0.14.11</id><title>v0.14.11</title></entry>
            </feed>
        """.trimIndent()
        assertEquals("0.14.12", AppUpdater.pickNewestTag(feed))
        // The feed's own <id>/<title> must not be mistaken for a release.
        assertNull(AppUpdater.pickNewestTag("<feed><title>Release notes</title></feed>"))
    }

    /** 0.14.10 is newer than 0.14.9 even though it sorts earlier as a string. */
    @Test fun versionOrderingIsNotLexicographic() {
        assertEquals("0.14.10", AppUpdater.pickNewestTag(
            """{"versions":[{"version":"0.14.9"},{"version":"0.14.10"}]}"""))
    }

    @Test fun cachedApkMustMatchBothApplicationAndReleaseVersion() {
        assertTrue(AppUpdater.matchesTargetApk(
            AppUpdater.ApkIdentity("com.ibis.expense.personal", "0.14.15"),
            "0.14.15",
            "com.ibis.expense.personal",
        ))
        assertFalse(AppUpdater.matchesTargetApk(
            AppUpdater.ApkIdentity("com.ibis.expense", "0.14.15"),
            "0.14.15",
            "com.ibis.expense.personal",
        ))
        assertFalse(AppUpdater.matchesTargetApk(
            AppUpdater.ApkIdentity("com.ibis.expense.personal", "0.14.14"),
            "0.14.15",
            "com.ibis.expense.personal",
        ))
        assertFalse(AppUpdater.matchesTargetApk(null, "0.14.15", "com.ibis.expense.personal"))
    }

    /** A vendor ROM without the per-app page must still land on a settings screen. */
    @Test fun aPermissionGrantThatNeedsTheFullListStillOpensSomething() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val updater = AppUpdater(context, "0.14.11")
        val intents = updater.installPermissionIntents()
        assertEquals(3, intents.size)
        // The per-app page first: it is the one that actually shows this app's switch.
        assertEquals(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, intents[0].action)
        assertEquals("package:${context.packageName}", intents[0].data.toString())
        assertEquals(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, intents[1].action)
        assertEquals(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intents[2].action)
        assertEquals(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, updater.installPermissionIntent().action)
    }

    @Test fun staleGenericAndOlderVersionCacheCannotSatisfyTheRequestedRelease() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val directory = java.nio.file.Files.createTempDirectory("updater-cache").toFile()
        try {
            java.io.File(directory, "update.apk").writeBytes(byteArrayOf(1))
            val old = AppUpdater.apkFile(directory, "0.14.14").apply { writeBytes(byteArrayOf(2)) }
            val wrongTarget = AppUpdater.apkFile(directory, "0.14.15").apply { writeBytes(byteArrayOf(3)) }
            val inspector: (java.io.File) -> AppUpdater.ApkIdentity? = {
                if (it == old || it == wrongTarget) AppUpdater.ApkIdentity(context.packageName, "0.14.14") else null
            }
            assertNull(AppUpdater.findCachedApk(directory, "0.14.15", inspector, context.packageName))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun validVersionBoundCacheSatisfiesTheMatchingReleaseOnly() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val directory = java.nio.file.Files.createTempDirectory("updater-cache").toFile()
        try {
            val target = AppUpdater.apkFile(directory, "0.14.15").apply { writeBytes(byteArrayOf(3)) }
            val inspector: (java.io.File) -> AppUpdater.ApkIdentity? = {
                AppUpdater.ApkIdentity(context.packageName, "0.14.15")
            }
            assertEquals(target, AppUpdater.findCachedApk(directory, "0.14.15", inspector, context.packageName))
            assertNull(AppUpdater.findCachedApk(directory, "0.14.16", inspector, context.packageName))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun aTransferFinishesAtTheDeclaredLengthWithoutWaitingForTheConnectionToClose() {
        val payload = ByteArray(96 * 1024) { (it % 251).toByte() }
        // A hand-written HTTP response so the socket can stay open after the last byte:
        // that is the shape a stalled keep-alive connection takes in the field.
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val out = socket.getOutputStream()
                    out.write(("HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\n" +
                        "Content-Type: application/octet-stream\r\n\r\n").toByteArray())
                    out.write(payload); out.flush()
                    Thread.sleep(20_000)
                }
            }
        }
        try {
            val context = org.robolectric.RuntimeEnvironment.getApplication()
            val updater = AppUpdater(context, "0.14.11") {
                AppUpdater.ApkIdentity(context.packageName, "0.14.11")
            }
            val url = "http://127.0.0.1:${server.localPort}/apk"
            val progress = mutableListOf<Int>()
            val file = runBlocking {
                withTimeout(8_000) {
                    updater.download(AppUpdater.Release("0.14.11", "", url), { progress += it })
                }
            }
            assertEquals(payload.size.toLong(), file.length())
            assertEquals(payload.toList(), file.readBytes().toList())
            assertEquals("update-0.14.11.apk", file.name)
            assertEquals(100, progress.last())
        } finally {
            server.close()
        }
    }

    /** Three mirrors plus the API, so a blocked api.github.com is not a failed check. */
    @Test fun everySourceIsQueriedInParallel() {
        assertEquals(3, AppUpdater.RELEASE_MIRRORS.size)
        assertTrue(AppUpdater.RELEASE_MIRRORS.all { it.startsWith("https://") && it.endsWith("/update-personal.json") })
        // A branch ref is cached for hours, so a release would stay invisible; @latest
        // follows the newest tag, which is written before that tag is pushed.
        assertTrue(AppUpdater.RELEASE_MIRRORS.all { it.contains("@latest/") })
        // update.json belongs to the older com.ibis.expense package; serving it here
        // would offer a build this app cannot install over itself.
        assertTrue(AppUpdater.RELEASE_MIRRORS.none { it.endsWith("/update.json") })
        // The jsDelivr entry points this project has used since 0.9.1.
        assertTrue(AppUpdater.RELEASE_MIRRORS.any { it.contains("cdn.jsdelivr.net") })
        assertTrue(AppUpdater.RELEASE_MIRRORS.any { it.contains("fastly.jsdelivr.net") })
        assertTrue(AppUpdater.RELEASE_MIRRORS.any { it.contains("gcore.jsdelivr.net") })
    }
}
