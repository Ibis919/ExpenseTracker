package net.ankio.ledger.data

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class RecognitionImagePolicyTest {
    @Test fun expiryIsLocalMidnightEvenOnShortAndLongDays() {
        val zone=ZoneId.of("America/New_York")
        for ((date,hours) in listOf("2026-03-08" to 23, "2026-11-01" to 25)) {
            val day=LocalDate.parse(date)
            val start=day.atStartOfDay(zone).toInstant().toEpochMilli()
            val end=day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            assertEquals(hours*3600000L,end-start)
            for (owner in listOf("SUCCEEDED","REVIEW","HISTORY","UNDO")) {
                assertTrue(RecognitionImagePolicy.keep(owner,end-2,true,RecognitionImagePolicy.startOfDay(end-1,zone)))
                assertFalse(RecognitionImagePolicy.keep(owner,end-2,true,RecognitionImagePolicy.startOfDay(end,zone)))
                assertFalse(RecognitionImagePolicy.keep(owner,end-2,false,start))
            }
        }
    }
    @Test fun failedOwnersNeverKeepAndActiveOwnersAlwaysKeep() {
        for (retain in listOf(true,false)) {
            for (state in listOf("FAILED","CANCELLED","NO_BILL","SKIPPED","DUPLICATE")) assertFalse(RecognitionImagePolicy.keep(state,2,retain,1))
            for (state in listOf("CAPTURING","QUEUED","RECOGNIZING")) assertTrue(RecognitionImagePolicy.keep(state,0,retain,1))
        }
    }
}
