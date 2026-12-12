package org.s22ihome.strava

import java.io.File

/** Where one ride stands with Strava. Persisted so nothing is lost across reboots or offline rides. */
data class LedgerEntry(
    val rideId: Long,
    val state: State,
    val attempts: Int = 0,
    /** Epoch millis; the queue won't touch this entry before then. */
    val notBefore: Long = 0,
    val uploadId: Long? = null,
    val activityId: Long? = null,
    val message: String? = null,
) {
    enum class State { PENDING, PROCESSING, DONE, FAILED }
}

interface UploadLedger {
    fun get(rideId: Long): LedgerEntry?
    fun put(entry: LedgerEntry)
    fun all(): List<LedgerEntry>
}

class FileUploadLedger(private val file: File) : UploadLedger {
    private val lock = Any()
    private var cache: MutableMap<Long, LedgerEntry>? = null

    override fun get(rideId: Long) = synchronized(lock) { entries()[rideId] }

    override fun put(entry: LedgerEntry) = synchronized(lock) {
        entries()[entry.rideId] = entry
        persist()
    }

    override fun all() = synchronized(lock) { entries().values.toList() }

    private fun entries(): MutableMap<Long, LedgerEntry> {
        cache?.let { return it }
        val loaded = LinkedHashMap<Long, LedgerEntry>()
        if (file.exists()) {
            try {
                @Suppress("UNCHECKED_CAST")
                val list = Json.parse(file.readText()) as? List<Map<String, Any?>> ?: emptyList()
                for (m in list) {
                    val id = m.long("ride_id") ?: continue
                    val state = runCatching { LedgerEntry.State.valueOf(m.string("state") ?: "") }.getOrNull() ?: continue
                    loaded[id] = LedgerEntry(
                        rideId = id,
                        state = state,
                        attempts = m.long("attempts")?.toInt() ?: 0,
                        notBefore = m.long("not_before") ?: 0,
                        uploadId = m.long("upload_id"),
                        activityId = m.long("activity_id"),
                        message = m.string("message"),
                    )
                }
            } catch (_: JsonException) {
                // Corrupt ledger: start over. Worst case a ride is offered again and
                // Strava's external_id de-duplication catches it.
            }
        }
        cache = loaded
        return loaded
    }

    private fun persist() {
        val list = entries().values.map {
            mapOf(
                "ride_id" to it.rideId,
                "state" to it.state.name,
                "attempts" to it.attempts,
                "not_before" to it.notBefore,
                "upload_id" to it.uploadId,
                "activity_id" to it.activityId,
                "message" to it.message,
            )
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(Json.write(list))
        if (!tmp.renameTo(file)) {
            file.writeText(tmp.readText())
            tmp.delete()
        }
    }
}

/**
 * Offline-safe upload queue. Call [enqueue] when a ride is saved and [drain] whenever there
 * might be work (after enqueue, on network-available, periodically). Each ride moves
 * PENDING → PROCESSING → DONE, or FAILED when Strava rejects the file outright.
 *
 * Deliberately synchronous: the Android side runs it on Dispatchers.IO.
 */
class StravaSync(
    private val uploader: StravaUploader,
    private val ledger: UploadLedger,
    /** Builds the upload for a ride; null if the ride no longer exists. */
    private val source: (rideId: Long) -> RideUpload?,
    private val isConnected: () -> Boolean,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()

    fun enqueue(rideId: Long) = synchronized(lock) {
        val existing = ledger.get(rideId)
        if (existing == null || existing.state == LedgerEntry.State.FAILED) {
            ledger.put(LedgerEntry(rideId, LedgerEntry.State.PENDING))
        }
    }

    fun status(rideId: Long): LedgerEntry? = ledger.get(rideId)

    /** Works through everything due now. Returns the entries it changed. */
    fun drain(): List<LedgerEntry> = synchronized(lock) {
        if (!isConnected()) return emptyList()
        val changed = mutableListOf<LedgerEntry>()
        val due = ledger.all()
            .filter { it.state == LedgerEntry.State.PENDING || it.state == LedgerEntry.State.PROCESSING }
            .filter { it.notBefore <= nowMs() }
            .sortedBy { it.rideId }
        for (entry in due) {
            val updated = step(entry)
            if (updated != entry) {
                ledger.put(updated)
                changed += updated
            }
            // Strava is rate-limited per app; once it says stop, stop for everything.
            if (updated.message?.contains("rate limit") == true) break
        }
        changed
    }

    private fun step(entry: LedgerEntry): LedgerEntry {
        var current = entry
        if (current.state == LedgerEntry.State.PENDING) {
            val ride = source(current.rideId)
                ?: return current.copy(state = LedgerEntry.State.FAILED, message = "Ride no longer exists")
            current = apply(current, uploader.upload(ride))
        }
        // Strava usually finishes processing within seconds, so poll a few times inline.
        var polls = 0
        while (current.state == LedgerEntry.State.PROCESSING && polls < MAX_INLINE_POLLS) {
            if (polls > 0) Thread.sleep(POLL_INTERVAL_MS)
            current = apply(current, uploader.poll(current.uploadId ?: break))
            polls++
        }
        return current
    }

    private fun apply(entry: LedgerEntry, outcome: UploadOutcome): LedgerEntry = when (outcome) {
        is UploadOutcome.Processing -> entry.copy(
            state = LedgerEntry.State.PROCESSING, uploadId = outcome.uploadId, message = "Processing on Strava",
        )
        is UploadOutcome.Done -> entry.copy(
            state = LedgerEntry.State.DONE, activityId = outcome.activityId, message = null,
        )
        is UploadOutcome.Duplicate -> entry.copy(
            state = LedgerEntry.State.DONE, activityId = outcome.activityId ?: entry.activityId,
            message = "Already on Strava",
        )
        is UploadOutcome.Rejected -> entry.copy(state = LedgerEntry.State.FAILED, message = outcome.reason)
        is UploadOutcome.RetryLater -> {
            val attempts = entry.attempts + 1
            val backoffSec = outcome.retryAfterSeconds ?: backoffSeconds(attempts)
            entry.copy(attempts = attempts, notBefore = nowMs() + backoffSec * 1000, message = outcome.reason)
        }
    }

    companion object {
        internal const val MAX_INLINE_POLLS = 5
        internal var POLL_INTERVAL_MS = 2_000L

        /** 1 min, 2, 4 … capped at 1 h. */
        fun backoffSeconds(attempts: Int): Long =
            (60L shl (attempts - 1).coerceIn(0, 6)).coerceAtMost(3600)

        fun activityUrl(activityId: Long) = "https://www.strava.com/activities/$activityId"
    }
}
