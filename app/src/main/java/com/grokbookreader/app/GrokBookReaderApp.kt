package com.grokbookreader.app

import android.app.Application
import com.grokbookreader.app.auth.AuthSession
import com.grokbookreader.app.auth.OkHttpFormClient
import com.grokbookreader.app.auth.XaiOAuthClient
import com.grokbookreader.app.data.SettingsRepository
import com.grokbookreader.app.cache.BookPageStore
import com.grokbookreader.app.comic.ComicStampCache
import com.grokbookreader.app.memory.BookMemoryRepository
import com.grokbookreader.app.memory.SharedPreferencesBookMemoryPersistence
import com.grokbookreader.app.network.GrokApiClient
import com.grokbookreader.app.playback.ReaderEngine
import com.grokbookreader.app.errors.ErrorLogRepository
import com.grokbookreader.app.errors.FileErrorLogPersistence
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
    lateinit var errorLogRepository: ErrorLogRepository
        private set
    lateinit var comicStampCache: ComicStampCache
    lateinit var characterGraphStore: com.grokbookreader.app.memory.CharacterGraphStore
        private set
    lateinit var bookAppMappingStore: com.grokbookreader.app.memory.BookAppMappingStore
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
        comicStampCache = ComicStampCache(storageDir = java.io.File(filesDir, ComicStampCache.ROOT_DIR_NAME))
        characterGraphStore = com.grokbookreader.app.memory.CharacterGraphStore(
            storageDir = java.io.File(filesDir, ComicStampCache.ROOT_DIR_NAME),
        )
        bookAppMappingStore = com.grokbookreader.app.memory.BookAppMappingStore(
            com.grokbookreader.app.memory.SharedPreferencesBookAppMappingPersistence(this),
        )
        errorLogRepository = ErrorLogRepository(
            FileErrorLogPersistence(java.io.File(filesDir, ErrorLogRepository.FILE_NAME)),
        )
        bookMemoryRepository = BookMemoryRepository(
            persistence = SharedPreferencesBookMemoryPersistence(this),
            targetLanguage = { settingsRepository.current().targetLanguage },
            sourceLanguage = { settingsRepository.current().sourceLanguage },
            maxGlossaryTerms = { settingsRepository.current().maxGlossaryTerms },
            maxRelationships = { settingsRepository.current().maxRelationships },
            onProfileDeleted = { profileId ->
                bookPageStore.clearBookPages(profileId)
                comicStampCache.clearBook(profileId)
                characterGraphStore.delete(profileId)
                bookAppMappingStore.removeProfile(profileId)
            },
            onMigrationLog = { msg ->
                errorLogRepository.record(
                    source = com.grokbookreader.app.errors.ErrorLogSource.TRANSLATION,
                    message = msg,
                    endpoint = "name-sanitizer",
                )
            },
        )
        // v71: scrub stale Translation: blocks from context.json and denied names from scene.json on startup.
        characterGraphStore.onCleanupLog = { msg ->
            errorLogRepository.record(
                source = com.grokbookreader.app.errors.ErrorLogSource.BOOK_MEMORY,
                message = msg,
                endpoint = "denied-name-cleanup",
            )
        }
        bookMemoryRepository.current().profiles.forEach { profile ->
            characterGraphStore.getOrMigrate(profile, settingsRepository.current().targetLanguage)
            val cleanedScene = com.grokbookreader.app.translation.SceneStore(java.io.File(filesDir, ComicStampCache.ROOT_DIR_NAME)).sanitize(profile.id, profile.deniedNames)
            val ctx = comicStampCache.getLastContext(profile.id)
            if (ctx.isNotBlank()) comicStampCache.setLastContext(profile.id, ctx)
            if (cleanedScene) {
                errorLogRepository.record(
                    source = com.grokbookreader.app.errors.ErrorLogSource.TRANSLATION,
                    message = "Name sanitizer cleaned scene.json for " + profile.title,
                    endpoint = "name-sanitizer",
                )
            }
        }
        usageStatsRepository = UsageStatsRepository(SharedPreferencesUsageStatsPersistence(this))
        grokApiClient.reasoningEfforts = { settingsRepository.current().reasoningEfforts }
        grokApiClient.onStreamFailure = { status, endpoint, body ->
            errorLogRepository.record(
                source = com.grokbookreader.app.errors.ErrorLogSource.TRANSLATION,
                message = "Comic stream request failed (HTTP " + status + ").",
                endpoint = endpoint,
                httpStatus = status,
                rawBody = body,
            )
        }
        grokApiClient.onReasoningRetry = { model, endpoint, errorBody ->
            errorLogRepository.record(
                source = com.grokbookreader.app.errors.ErrorLogSource.TRANSLATION,
                message = model + " rejected the reasoning effort; retried once without it.",
                endpoint = endpoint,
                httpStatus = 400,
                rawBody = errorBody,
            )
        }
        grokApiClient.ttsOptions = {
            com.grokbookreader.app.network.TtsOptions.from(
                settingsRepository.current(),
                bookMemoryRepository.activeProfile(),
            )
        }
        grokApiClient.onTtsRetry = { errorBody ->
            errorLogRepository.record(
                source = com.grokbookreader.app.errors.ErrorLogSource.TTS,
                message = "xAI rejected a new speech option; retried once with basic speech settings.",
                endpoint = "POST /v1/tts",
                httpStatus = 400,
                rawBody = errorBody,
            )
        }
        readerEngine = ReaderEngine(
            this,
            settingsRepository,
            grokApiClient,
            authSession,
            bookMemoryRepository,
            usageStatsRepository,
            bookPageStore,
            errorLogRepository,
        )
    }

    companion object {
        lateinit var instance: GrokBookReaderApp
            private set
    }
}
