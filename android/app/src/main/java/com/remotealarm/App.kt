package com.remotealarm

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Done at launch so that Android 13+ asks for permission to show notifications the first time the app opens.
        AlarmService.createChannel(this)
        UpcomingAlarm.createChannel(this)
        SyncScheduler.ensurePeriodic(this)
    }
}
