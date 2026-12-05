package com.dosely.app

import android.app.Application
import com.dosely.app.data.DoselyDatabase
import com.dosely.app.domain.SystemTimeProvider

class DoselyApplication : Application() {
    val container: AppContainer by lazy {
        AppContainer(DoselyDatabase.build(this), SystemTimeProvider)
    }
}
