package com.grokbookreader.app.auth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class XaiOAuthClient(
    private val http: FormHttpClient,
    private val tokenStore: OAuthTokenStore,
    private val clock: EpochClock = EpochClock { System.currentTimeMillis() / 1000L },
    private val sleeper: PollSleeper = PollSleeper { seconds -> delay(seconds * 1000L) },
    private val refreshMutex: Mutex = Mutex(),
    private val deviceEndpoint: String = DEVICE_ENDPOINT,
    private val tokenEndpoint: String = TOKEN_ENDPOINT,
) {
    private val immediatePoll = Channel<Unit>(Channel.CONFLATED)

    fun hasRefreshableTokens(): Boolean = !tokenStore.load()?.refreshToken.isNullOrBlank()

    fun currentTokens(): OAuthTokens? = tokenStore.load()

    fun signOut() {
        tokenStore.clear()
    }

    fun requestImmediatePoll() {
        immediatePoll.trySend(Unit)
    }

    fun requestDeviceCode(clientId: String): DeviceCodeChallenge {
        val response = try {
            http.postForm(
                deviceEndpoint,
                mapOf(
                    "client_id" to clientId,
                    "scope" to SCOPES,
                ),
            )
        } catch (error: java.io.IOException) {
            throw XaiAuthException(
                error.message ?: "Grok OAuth device authorization failed.",
                rawBody = error.toString(),
                endpoint = "POST /oauth2/device/code",
            )
        }
        if (!response.isSuccessful) {
            throw XaiAuthException(
                OAuthJson.parseError(response.body)
                    ?: "xAI device authorization failed (${response.statusCode}).",
                statusCode = response.statusCode,
                rawBody = response.body,
                endpoint = "POST /oauth2/device/code",
            )
        }
        return OAuthJson.parseDeviceCode(response.body)
    }

    suspend fun pollForTokens(
        clientId: String,
        challenge: DeviceCodeChallenge,
        isCancelled: () -> Boolean = { false },
        onStatus: (String) -> Unit = {},
    ): OAuthTokens {
        drainImmediatePolls()
        val deadline = clock.nowEpochSeconds() + challenge.expiresInSeconds
        var interval = challenge.intervalSeconds.coerceAtLeast(1L)
        while (clock.nowEpochSeconds() < deadline) {
            if (isCancelled()) throw CancellationException("Authorization cancelled")
            val remaining = (deadline - clock.nowEpochSeconds()).coerceAtLeast(0L)
            waitForIntervalOrWake(interval.coerceAtMost(remaining.coerceAtLeast(1L)))
            if (isCancelled()) throw CancellationException("Authorization cancelled")
            if (clock.nowEpochSeconds() >= deadline) break

            val response = try {
                http.postForm(
                    tokenEndpoint,
                    mapOf(
                        "grant_type" to DEVICE_CODE_GRANT,
                        "client_id" to clientId,
                        "device_code" to challenge.deviceCode,
                    ),
                )
            } catch (error: IOException) {
                if (!isTransientNetworkError(error)) {
                    throw XaiAuthException(
                        error.message ?: "Grok OAuth token request failed.",
                        rawBody = error.toString(),
                        endpoint = "POST /oauth2/token",
                    )
                }
                onStatus(WAITING_FOR_NETWORK)
                continue
            }
            when (val outcome = OAuthJson.classifyPollResponse(response, clock.nowEpochSeconds())) {
                is DevicePollOutcome.Success -> {
                    tokenStore.save(outcome.tokens)
                    return outcome.tokens
                }
                DevicePollOutcome.Pending -> {
                    onStatus(WAITING_FOR_AUTHORIZATION)
                    continue
                }
                DevicePollOutcome.SlowDown -> {
                    interval += 5L
                    onStatus(WAITING_FOR_AUTHORIZATION)
                    continue
                }
                is DevicePollOutcome.Denied -> throw XaiAuthException(
                    outcome.message,
                    statusCode = response.statusCode,
                    rawBody = response.body,
                    endpoint = "POST /oauth2/token",
                )
                is DevicePollOutcome.Expired -> throw XaiAuthException(
                    outcome.message,
                    statusCode = response.statusCode,
                    rawBody = response.body,
                    endpoint = "POST /oauth2/token",
                )
                is DevicePollOutcome.Failed -> throw XaiAuthException(
                    outcome.message,
                    statusCode = response.statusCode,
                    rawBody = response.body,
                    endpoint = "POST /oauth2/token",
                )
            }
        }
        throw XaiAuthException("Authorization code expired, please try again")
    }

    suspend fun getValidAccessToken(clientId: String): String = refreshMutex.withLock {
        val tokens = tokenStore.load()
            ?: throw XaiAuthException("Sign in with Grok OAuth in Settings.")
        val now = clock.nowEpochSeconds()
        if (tokens.expiresAtEpochSeconds > now + 60L) {
            return tokens.accessToken
        }
        val response = try {
            http.postForm(
                tokenEndpoint,
                mapOf(
                    "grant_type" to "refresh_token",
                    "client_id" to clientId,
                    "refresh_token" to tokens.refreshToken,
                ),
            )
        } catch (error: java.io.IOException) {
            throw XaiAuthException(
                error.message ?: "Grok OAuth refresh failed.",
                rawBody = error.toString(),
                endpoint = "POST /oauth2/token",
            )
        }
        if (!response.isSuccessful) {
            throw XaiAuthException(
                "Grok OAuth session expired or was revoked. Sign in again in Settings.",
                statusCode = response.statusCode,
                rawBody = response.body,
                endpoint = "POST /oauth2/token",
            )
        }
        val refreshed = try {
            OAuthJson.parseTokens(response.body, clock.nowEpochSeconds(), tokens.refreshToken)
        } catch (error: Exception) {
            throw XaiAuthException(
                "Grok OAuth refresh failed. Sign in again in Settings.",
                statusCode = response.statusCode,
                rawBody = response.body.ifBlank { error.message.orEmpty() },
                endpoint = "POST /oauth2/token",
            )
        }
        tokenStore.save(refreshed)
        refreshed.accessToken
    }

    private suspend fun waitForIntervalOrWake(seconds: Long) {
        coroutineScope {
            val sleepJob = launch { sleeper.sleepSeconds(seconds) }
            val wakeJob = launch { immediatePoll.receive() }
            select<Unit> {
                sleepJob.onJoin { }
                wakeJob.onJoin { }
            }
            sleepJob.cancel()
            wakeJob.cancel()
        }
    }

    private fun drainImmediatePolls() {
        while (immediatePoll.tryReceive().isSuccess) {
            // Drop stale resume/Check Now signals from a previous login attempt.
        }
    }

    companion object {
        const val DEVICE_ENDPOINT = "https://auth.x.ai/oauth2/device/code"
        const val TOKEN_ENDPOINT = "https://auth.x.ai/oauth2/token"
        const val DEFAULT_CLIENT_ID = "b1a00492-073a-47ea-816f-4c329264a828"
        const val SCOPES = "openid profile email offline_access grok-cli:access api:access"
        const val DEVICE_CODE_GRANT = "urn:ietf:params:oauth:grant-type:device_code"
        const val WAITING_FOR_AUTHORIZATION = "Waiting for authorization…"
        const val WAITING_FOR_NETWORK = "Waiting for network / authorization…"

        fun isTransientNetworkError(error: Throwable): Boolean {
            var current: Throwable? = error
            while (current != null) {
                if (current is UnknownHostException ||
                    current is SocketTimeoutException ||
                    current is ConnectException ||
                    current is IOException
                ) {
                    return true
                }
                current = current.cause
            }
            return false
        }
    }
}
