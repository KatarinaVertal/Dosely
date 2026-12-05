package com.dosely.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.dosely.app.ui.DoselyApp
import com.dosely.app.ui.theme.DoselyTheme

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
}
