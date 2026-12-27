package com.grokbookreader.app

import android.app.Application
import com.grokbookreader.app.auth.AuthSession
import com.grokbookreader.app.auth.OkHttpFormClient
import com.grokbookreader.app.auth.XaiOAuthClient
import com.grokbookreader.app.data.SettingsRepository
import com.grokbookreader.app.cache.BookPageStore
import com.grokbookreader.app.memory.BookMemoryRepository
import com.grokbookreader.app.memory.SharedPreferencesBookMemoryPersistence
import com.grokbookreader.app.network.GrokApiClient
import com.grokbookreader.app.playback.ReaderEngine
import com.grokbookreader.app.usage.SharedPreferencesUsageStatsPersistence
import com.grokbookreader.app.usage.UsageStatsRepository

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
    lateinit var bookMemoryRepository: BookMemoryRepository
        private set
    lateinit var usageStatsRepository: UsageStatsRepository
        private set
    lateinit var bookPageStore: BookPageStore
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
        bookPageStore = BookPageStore(java.io.File(filesDir, BookPageStore.ROOT_DIR_NAME))
        bookMemoryRepository = BookMemoryRepository(
            persistence = SharedPreferencesBookMemoryPersistence(this),
            maxGlossaryTerms = { settingsRepository.current().maxGlossaryTerms },
            onProfileDeleted = { profileId -> bookPageStore.clearBookPages(profileId) },
        )
        usageStatsRepository = UsageStatsRepository(SharedPreferencesUsageStatsPersistence(this))
        readerEngine = ReaderEngine(
            this,
            settingsRepository,
            grokApiClient,
            authSession,
            bookMemoryRepository,
            usageStatsRepository,
            bookPageStore,
        )
    }

    companion object {
        lateinit var instance: GrokBookReaderApp
            private set
    }
}
