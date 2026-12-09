package com.hina.player

import android.app.Application
import com.hina.player.data.HinaStorage

class HinaApplication : Application() {
    lateinit var storage: HinaStorage
        private set

    override fun onCreate() {
        super.onCreate()
        storage = HinaStorage(this)
    }
}
