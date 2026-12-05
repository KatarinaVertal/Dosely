package com.dosely.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import com.dosely.app.ui.DoselyApp
import com.dosely.app.ui.theme.DoselyTheme
import kotlinx.coroutines.launch

/** Single activity hosting the Compose navigation graph (DESIGN.md section 5). */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as DoselyApplication).container
        setContent {
            DoselyTheme {
                DoselyApp(container = container)
            }
        }
    }

    /**
     * Launch and resume: rebuild occurrences from Room (downtime recovery for Today and Yesterday, the rolling
     * five-day horizon and zone re-resolution, DESIGN.md section 4.4). Room runs the transaction off the main thread.
     * A failed pass is rolled back and reported in the UI with Retry instead of crashing; every resume retries.
     */
    override fun onResume() {
        super.onResume()
        val sync = (application as DoselyApplication).container.scheduleSync
        lifecycleScope.launch { sync.run() }
    }
}
