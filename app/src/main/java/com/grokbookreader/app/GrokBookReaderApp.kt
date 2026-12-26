package com.grokbookreader.app

import android.app.Application
import com.grokbookreader.app.auth.AuthSession
import com.grokbookreader.app.auth.OkHttpFormClient
import com.grokbookreader.app.auth.XaiOAuthClient
import com.grokbookreader.app.data.SettingsRepository
import com.grokbookreader.app.network.GrokApiClient
import com.grokbookreader.app.playback.ReaderEngine

class GrokBookReaderApp : Application() {
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var grokApiClient: GrokApiClient
        private set
    lateinit var oauthClient: XaiOAuthClient
        private set
    lateinit var authSession: AuthSession
        private set
    lateinit var readerEngine: ReaderEngine
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settingsRepository = SettingsRepository(this)
        grokApiClient = GrokApiClient()
        oauthClient = XaiOAuthClient(
            http = OkHttpFormClient(),
            tokenStore = settingsRepository.credentials,
        )
        authSession = AuthSession(settingsRepository, settingsRepository.credentials, oauthClient)
        readerEngine = ReaderEngine(this, settingsRepository, grokApiClient, authSession)
    }

    companion object {
        lateinit var instance: GrokBookReaderApp
            private set
    }
}
