package com.dosely.app

import android.app.Application
import com.dosely.app.data.DoselyDatabase
import com.dosely.app.data.SharedPreferencesZoneNoticeStore
import com.dosely.app.domain.SystemTimeProvider
import com.dosely.app.reminders.AndroidReminderPlatform

class DoselyApplication : Application() {
    private val reminderPlatform by lazy { AndroidReminderPlatform(this) }

    val container: AppContainer by lazy {
        AppContainer(DoselyDatabase.build(this), SystemTimeProvider, reminderPlatform, SharedPreferencesZoneNoticeStore(this))
    }

    override fun onCreate() {
        super.onCreate()
        // Separate channels for dose reminders and Low stock (DESIGN.md section 8).
        reminderPlatform.createChannels()
    }
}
