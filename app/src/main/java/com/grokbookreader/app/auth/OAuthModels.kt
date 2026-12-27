package com.grokbookreader.app.auth

data class DeviceCodeChallenge(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val verificationUriComplete: String?,
    val expiresInSeconds: Long,
    val intervalSeconds: Long,
) {
    val signInUrl: String
        get() = verificationUriComplete?.takeIf { it.isNotBlank() } ?: verificationUri
}

data class OAuthTokens(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtEpochSeconds: Long,
)

data class FormHttpResponse(
    val statusCode: Int,
    val body: String,
) {
    val isSuccessful: Boolean get() = statusCode in 200..299
}

fun interface FormHttpClient {
    fun postForm(url: String, fields: Map<String, String>): FormHttpResponse
}

fun interface EpochClock {
    fun nowEpochSeconds(): Long
}

fun interface PollSleeper {
    suspend fun sleepSeconds(seconds: Long)
}

interface OAuthTokenStore {
    fun load(): OAuthTokens?
    fun save(tokens: OAuthTokens)
    fun clear()
}

class InMemoryOAuthTokenStore(
    initial: OAuthTokens? = null,
) : OAuthTokenStore {
    @Volatile
    private var tokens: OAuthTokens? = initial

    override fun load(): OAuthTokens? = tokens

    override fun save(tokens: OAuthTokens) {
        this.tokens = tokens
    }

    override fun clear() {
        tokens = null
    }
}

class XaiAuthException(
    message: String,
    val statusCode: Int? = null,
    val rawBody: String = "",
    val endpoint: String = "",
) : RuntimeException(message)

sealed class DevicePollOutcome {
    data class Success(val tokens: OAuthTokens) : DevicePollOutcome()
    data object Pending : DevicePollOutcome()
    data object SlowDown : DevicePollOutcome()
    data class Denied(val message: String = "Authorization denied") : DevicePollOutcome()
    data class Expired(val message: String = "Authorization code expired, please try again") : DevicePollOutcome()
    data class Failed(val message: String) : DevicePollOutcome()
}

sealed class DeviceLoginState {
    data object Idle : DeviceLoginState()
    data object Requesting : DeviceLoginState()
    data class Waiting(
        val userCode: String,
        val signInUrl: String,
        val expiresInSeconds: Long,
        val status: String = "Waiting for authorization…",
    ) : DeviceLoginState()
    data object Success : DeviceLoginState()
    data class Error(val message: String) : DeviceLoginState()
    data object Cancelled : DeviceLoginState()
}
