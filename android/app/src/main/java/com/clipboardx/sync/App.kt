package com.clipboardx.sync

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        SyncRepository.init(this)
    }
}
