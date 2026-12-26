package com.grokbookreader.app.auth

import com.grokbookreader.app.data.SecureCredentialStore
import com.grokbookreader.app.data.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AuthSession(
    private val settingsRepository: SettingsRepository,
    private val credentials: SecureCredentialStore,
    private val oauth: XaiOAuthClient,
) {
    fun mode(): AuthMode = settingsRepository.current().authMode

    fun clientId(): String =
        settingsRepository.current().oauthClientId.ifBlank { XaiOAuthClient.DEFAULT_CLIENT_ID }

    fun isConfigured(): Boolean = when (mode()) {
        AuthMode.API_KEY -> credentials.hasApiKey()
        AuthMode.OAUTH -> oauth.hasRefreshableTokens()
    }

    fun statusLabel(): String = when (mode()) {
        AuthMode.OAUTH -> if (oauth.hasRefreshableTokens()) {
            "Signed in with Grok OAuth"
        } else {
            "Grok OAuth sign-in needed"
        }
        AuthMode.API_KEY -> if (credentials.hasApiKey()) {
            "API Key configured"
        } else {
            "API Key needed"
        }
    }

    suspend fun getValidAccessToken(): String = withContext(Dispatchers.IO) {
        when (mode()) {
            AuthMode.API_KEY -> {
                val key = credentials.getApiKey()
                if (key.isBlank()) {
                    throw XaiAuthException("Add your xAI API key in Settings.")
                }
                key
            }
            AuthMode.OAUTH -> oauth.getValidAccessToken(clientId())
        }
    }

    fun signOutOAuth() {
        oauth.signOut()
    }
}
