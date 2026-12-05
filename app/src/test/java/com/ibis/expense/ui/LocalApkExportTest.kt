package com.ibis.expense.ui

import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalApkExportTest {
    @get:Rule val temp = TemporaryFolder()
    private fun apk() = temp.newFile("base.apk").apply { writeBytes(ByteArray(24001) { it.toByte() }) }

    @Test fun copiesExactBytesFromFallbackSource() {
        val file = apk()
        val source = localApkSource(null, file.path, emptyArray())
        assertEquals(file, source)
        val target = ByteArrayOutputStream()
        copyLocalApk(source, { target }, { target.toByteArray().inputStream() })
        assertArrayEquals(file.readBytes(), target.toByteArray())
    }

    @Test fun refusesBaseOfSplitInstall() {
        val file = apk()
        assertThrows(IOException::class.java) { localApkSource(file.path, file.path, arrayOf("config.apk")) }
    }

    @Test fun refusesMissingSource() {
        assertThrows(IOException::class.java) { localApkSource(null, temp.root.resolve("missing").path, null) }
    }

    @Test fun refusesUnwritableDocument() {
        assertThrows(IOException::class.java) { copyLocalApk(apk(), { null }, { error("unexpected read") }) }
    }

    @Test fun rejectsCorruptDocumentEvenWhenByteCountMatches() {
        val target = ByteArrayOutputStream()
        assertThrows(IOException::class.java) {
            copyLocalApk(apk(), { target }, {
                target.toByteArray().apply { this[42] = this[42].inc() }.inputStream()
            })
        }
    }

    @Test fun detectsSilentShortWrite() {
        val target = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) = super.write(b, off, len - 1)
        }
        assertThrows(IOException::class.java) {
            copyLocalApk(apk(), { target }, { target.toByteArray().inputStream() })
        }
    }
}
