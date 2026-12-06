package com.dosely.app.data

import android.util.Log
import com.dosely.app.domain.TimeProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Runs the launch / resume reconciliation pass (DESIGN.md section 4.4) without letting a failed Room write close
 * the app (DESIGN.md sections 8 and 11). [ScheduleReconciler.reconcileAll] runs in one transaction, so a failure
 * rolls back and the saved items, doses and reminder plans stay as they were. The failure is exposed through
 * [failure] so the UI can show a brief error with Retry; the next resume retries as well.
 *
 * After each pass, successful or not, [platformSync] reconciles the Android side from stored state: it retries
 * recorded cancellations, arms current plans, posts pending Low stock events and re-arms the maintenance alarm that
 * extends the rolling horizon (DESIGN.md sections 4.4 and 8).
 *
 * Every pass first records the current zone with [zoneNotice]: a zone different from the stored one sets the pending
 * flag of the time zone change notice (DESIGN.md section 4.4, step 10). This is the one place all entry points share
 * (launch, resume, maintenance, the zone and time receivers, an open Today that sees a zone change).
 */
class ScheduleSync(
    private val reconciler: ScheduleReconciler,
    private val platformSync: PlatformSyncHook? = null,
    private val zoneNotice: ZoneChangeNotice? = null,
    private val timeProvider: TimeProvider? = null,
) {

    private val mutex = Mutex()
    private var failures = 0L
    private val _failure = MutableStateFlow<Long?>(null)

    /** Null while the last pass succeeded; otherwise a number that changes with every failed pass. */
    val failure: StateFlow<Long?> = _failure.asStateFlow()

    /** Reconciles every item. Returns false, and keeps the app running, when the pass could not be written. */
    suspend fun run(): Boolean {
        observeZone()
        val succeeded = reconcile()
        platformSync?.afterCommit()
        return succeeded
    }

    private suspend fun observeZone() {
        if (zoneNotice == null || timeProvider == null) return
        try {
            withContext(Dispatchers.IO) { zoneNotice.observe(timeProvider.zone().id) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Recording the time zone failed", e)
        }
    }

    private suspend fun reconcile(): Boolean = mutex.withLock {
        try {
            reconciler.reconcileAll()
            _failure.value = null
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Schedule reconciliation failed; the transaction was rolled back", e)
            _failure.value = ++failures
            false
        }
    }

    private companion object {
        const val TAG = "ScheduleSync"
    }
}
