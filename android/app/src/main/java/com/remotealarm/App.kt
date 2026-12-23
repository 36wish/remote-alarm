package com.remotealarm

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        SyncScheduler.ensurePeriodic(this)
    }
}
