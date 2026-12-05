package com.dosely.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import com.dosely.app.reminders.ReminderIntents
import com.dosely.app.ui.DoselyApp
import com.dosely.app.ui.theme.DoselyTheme
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

/** Single activity hosting the Compose navigation graph (DESIGN.md section 5). */
class MainActivity : ComponentActivity() {

    /** A dose notification was tapped while the app was open: show Today (DESIGN.md section 8). */
    private val openTodayRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as DoselyApplication).container
        setContent {
            DoselyTheme {
                DoselyApp(container = container, openTodayRequests = openTodayRequests)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == ReminderIntents.ACTION_OPEN_TODAY) openTodayRequests.tryEmit(Unit)
    }

    /**
     * Launch and resume: rebuild occurrences from Room (downtime recovery for Today and Yesterday, the rolling
     * five-day horizon and zone re-resolution, DESIGN.md section 4.4), then reconcile Android alarms, notifications
     * and pending Low stock events from stored state. Room runs the transaction off the main thread. A failed pass is
     * rolled back and reported in the UI with Retry instead of crashing; every resume retries.
     */
    override fun onResume() {
        super.onResume()
        val sync = (application as DoselyApplication).container.scheduleSync
        lifecycleScope.launch { sync.run() }
    }
}
