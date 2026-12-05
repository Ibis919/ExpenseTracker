package net.ankio.ledger.updater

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
}
