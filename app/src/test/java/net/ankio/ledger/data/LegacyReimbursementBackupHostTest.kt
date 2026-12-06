package net.ankio.ledger.data

import net.ankio.ledger.capture.ChannelSettings
import net.ankio.ledger.core.Capture
import net.ankio.ledger.core.Direction
import net.ankio.ledger.core.ParsedBill
import net.ankio.ledger.core.RecordState
import net.ankio.ledger.core.Source
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Backups made while the retired reimbursement feature existed must still restore unchanged. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class LegacyReimbursementBackupHostTest {
    private val context = RuntimeEnvironment.getApplication()
    private val stores = mutableListOf<Pair<String, LedgerStore>>()
    private fun store() = "legacy-metadata-${UUID.randomUUID()}.db".let { name ->
        LedgerStore(context, name).also { stores += name to it }
    }
    @After fun cleanup() { stores.forEach { (name, store) -> store.close(); context.deleteDatabase(name) } }

    private val at = 1_800_000_000_000L
    private fun bill(store: LedgerStore) = store.saveEdited(LedgerRecord(
        capture = Capture(Source.MANUAL, "manual", "", at),
        bill = ParsedBill(1234, Direction.EXPENSE, "合成商户", "交通", at, null, true, "", true),
        state = RecordState.POSTED, note = "合成备注", tags = listOf("差旅")))

    @Test fun oldJsonBackupWithReimbursementMetadataRestoresAndIsIgnored() {
        val source = store()
        val saved = bill(source)
        val json = JSONObject(LedgerBackup.encode(source, ChannelSettings(context)))
        json.put("reimbursement", JSONObject().put("version", 1)
            .put("expenses", JSONArray()).put("claims", JSONArray()).put("items", JSONArray())
            .put("attachments", JSONArray()).put("links", JSONArray()).put("repayments", JSONArray()))
        val rows = json.getJSONArray("records")
        for (index in 0 until rows.length()) rows.getJSONObject(index).put("requiresReimbursement", true)

        val target = store()
        assertEquals(1, LedgerBackup.restore(target, LedgerBackup.decode(json.toString().byteInputStream())))
        val restored = target.all().single()
        assertEquals(saved.uid, restored.uid)
        assertEquals(1234L, restored.bill.amountCents)
        assertEquals("合成备注", restored.note)
        assertEquals(listOf("差旅"), restored.tags)

        // A backup written today must not reintroduce the retired metadata.
        val encoded = JSONObject(LedgerBackup.encode(target, ChannelSettings(context)))
        assertFalse(encoded.has("reimbursement"))
        val fresh = encoded.getJSONArray("records")
        for (index in 0 until fresh.length()) assertFalse(fresh.getJSONObject(index).has("requiresReimbursement"))
    }

    @Test fun oldZipArchiveWithOriginalEntriesRestoresWithoutThem() {
        val source = store()
        bill(source)
        val ledger = JSONObject(LedgerBackup.encode(source, ChannelSettings(context)))
        val manifest = JSONObject().put("format", "simple-ledger-archive").put("version", 1)
            .put("ledger", ledger).put("merchantIcons", JSONObject())
        val orphan = ByteArray(64) { it.toByte() }
        val hash = MessageDigest.getInstance("SHA-256").digest(orphan).joinToString("") { "%02x".format(it) }
        val archive = ByteArrayOutputStream()
        ZipOutputStream(archive).use { zip ->
            zip.putNextEntry(ZipEntry("originals/$hash.bin"))
            zip.write(orphan)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }

        val target = store()
        LedgerArchive.read(archive.toByteArray().inputStream(), context.cacheDir).use { prepared ->
            assertEquals(1, prepared.recordCount)
            assertEquals(1, LedgerArchive.restore(target, prepared))
        }
        assertEquals(1, target.all().size)
        assertEquals(1234L, target.all().single().bill.amountCents)

        // Archives written today carry no reimbursement metadata and no originals/ entries.
        val fresh = ByteArrayOutputStream()
        assertEquals(1, LedgerArchive.write(source, ChannelSettings(context), fresh).records)
        val names = mutableListOf<String>()
        ZipInputStream(fresh.toByteArray().inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                names += entry.name
                if (entry.name == "manifest.json") {
                    val text = zip.readBytes().toString(Charsets.UTF_8)
                    assertFalse(text.contains("reimbursement"))
                    assertFalse(text.contains("requiresReimbursement"))
                }
            }
        }
        assertTrue(names.none { it.startsWith("originals/") })
    }
}