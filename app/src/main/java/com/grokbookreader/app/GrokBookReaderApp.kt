package com.grokbookreader.app

import android.app.Application
import com.grokbookreader.app.data.SettingsRepository
import com.grokbookreader.app.network.GrokApiClient
import com.grokbookreader.app.playback.ReaderEngine

class GrokBookReaderApp : Application() {
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var grokApiClient: GrokApiClient
        private set
    lateinit var readerEngine: ReaderEngine
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settingsRepository = SettingsRepository(this)
        grokApiClient = GrokApiClient()
        readerEngine = ReaderEngine(this, settingsRepository, grokApiClient)
    }

    companion object {
        lateinit var instance: GrokBookReaderApp
            private set
    }
}
