package com.grokbookreader.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import com.grokbookreader.app.auth.OAuthTokenStore
import com.grokbookreader.app.auth.OAuthTokens

class SecureCredentialStore(context: Context) : OAuthTokenStore {
    private val prefs: SharedPreferences = createPrefs(context.applicationContext)

    fun getApiKey(): String = prefs.getString(KEY_API, "")?.trim().orEmpty()

    fun setApiKey(value: String) {
        prefs.edit().putString(KEY_API, value.trim()).apply()
    }

    fun hasApiKey(): Boolean = getApiKey().isNotBlank()

    override fun load(): OAuthTokens? {
        val access = prefs.getString(KEY_ACCESS, null)?.trim().orEmpty()
        val refresh = prefs.getString(KEY_REFRESH, null)?.trim().orEmpty()
        val expiresAt = prefs.getLong(KEY_EXPIRES_AT, -1L)
        if (access.isBlank() || refresh.isBlank() || expiresAt <= 0L) return null
        return OAuthTokens(access, refresh, expiresAt)
    }

    override fun save(tokens: OAuthTokens) {
        prefs.edit()
            .putString(KEY_ACCESS, tokens.accessToken)
            .putString(KEY_REFRESH, tokens.refreshToken)
            .putLong(KEY_EXPIRES_AT, tokens.expiresAtEpochSeconds)
            .apply()
    }

    override fun clear() {
        prefs.edit()
            .remove(KEY_ACCESS)
            .remove(KEY_REFRESH)
            .remove(KEY_EXPIRES_AT)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "grok_secure_prefs"
        private const val KEY_API = "xai_api_key"
        private const val KEY_ACCESS = "oauth_access_token"
        private const val KEY_REFRESH = "oauth_refresh_token"
        private const val KEY_EXPIRES_AT = "oauth_expires_at"

        private fun createPrefs(context: Context): SharedPreferences {
            return try {
                val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
                EncryptedSharedPreferences.create(
                    PREFS_NAME,
                    masterKeyAlias,
                    context,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
                )
            } catch (_: Exception) {
                context.getSharedPreferences("${PREFS_NAME}_fallback", Context.MODE_PRIVATE)
            }
        }
    }
}
