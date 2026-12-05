package net.ankio.ledger.data

import java.time.Instant
import java.time.ZoneId

/** Evaluated per owner: an expired bill never borrows a live task's reference. */
internal object RecognitionImagePolicy {
    val active = setOf("CAPTURING", "QUEUED", "RECOGNIZING")
    private val completed = setOf("HISTORY", "UNDO", "SUCCEEDED", "REVIEW")
    fun startOfDay(now:Long, zone:ZoneId = ZoneId.systemDefault()):Long =
        Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
    fun keep(state:String, at:Long, retain:Boolean, today:Long):Boolean =
        state in active || retain && state in completed && at >= today
}
