package net.ankio.ledger.ui

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException

class LocalApkCopyTest {
    @get:Rule val files = TemporaryFolder()
    private val bytes = ByteArray(32001) { (it * 13).toByte() }

    @Test fun exactCopyClosesOutputBeforeVerification() {
        val source = files.newFile().apply { writeBytes(bytes) }
        var closed = false
        val target = object : ByteArrayOutputStream() { override fun close() { closed = true } }
        copyVerifiedApk(source, { target }, {
            assertTrue(closed)
            target.toByteArray().inputStream()
        })
        assertArrayEquals(bytes, target.toByteArray())
    }

    @Test fun truncatedExtendedAndSameLengthCorruptOutputsFail() {
        val source = files.newFile().apply { writeBytes(bytes) }
        for (invalid in listOf(bytes.drop(1).toByteArray(), bytes + 0, bytes.clone().apply { this[0] = 1 })) {
            assertThrows(IOException::class.java) { copyVerifiedApk(source, { ByteArrayOutputStream() }, { invalid.inputStream() }) }
        }
        assertArrayEquals(bytes, source.readBytes())
    }

    @Test fun inaccessibleTargetsFailWithoutChangingSource() {
        val source = files.newFile().apply { writeBytes(bytes) }
        assertThrows(IOException::class.java) { copyVerifiedApk(source, { null }, { error("unexpected read") }) }
        assertThrows(IOException::class.java) { copyVerifiedApk(source, { ByteArrayOutputStream() }, { null }) }
        assertArrayEquals(bytes, source.readBytes())
    }

    @Test fun splitInstallationRejectedEvenWithReadableBase() {
        val source = files.newFile().apply { writeBytes(bytes) }
        assertThrows(IOException::class.java) { installedApk(null, source.path, arrayOf("split.apk")) }
        assertEquals(source, installedApk(null, source.path, emptyArray()))
    }
}
