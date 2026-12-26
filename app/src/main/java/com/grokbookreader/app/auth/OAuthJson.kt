package com.grokbookreader.app.auth

import org.json.JSONObject

object OAuthJson {
    fun parseDeviceCode(body: String): DeviceCodeChallenge {
        val json = JSONObject(body)
        val deviceCode = json.optString("device_code")
        val userCode = json.optString("user_code")
        val verificationUri = json.optString("verification_uri")
        val verificationUriComplete = json.optString("verification_uri_complete").ifBlank { null }
        val expiresIn = json.optLong("expires_in", -1L)
        val interval = if (json.has("interval") && !json.isNull("interval")) {
            json.optLong("interval", 5L)
        } else {
            5L
        }
        if (deviceCode.isBlank() || userCode.isBlank() || (verificationUri.isBlank() && verificationUriComplete.isNullOrBlank())) {
            throw XaiAuthException("xAI returned an invalid device authorization response.")
        }
        if (expiresIn <= 0L) {
            throw XaiAuthException("xAI returned an invalid device authorization expiry.")
        }
        return DeviceCodeChallenge(
            deviceCode = deviceCode,
            userCode = userCode,
            verificationUri = verificationUri.ifBlank { verificationUriComplete.orEmpty() },
            verificationUriComplete = verificationUriComplete,
            expiresInSeconds = expiresIn,
            intervalSeconds = interval.coerceAtLeast(0L).let { if (it == 0L) 5L else it },
        )
    }

    fun parseTokens(
        body: String,
        nowEpochSeconds: Long,
        previousRefreshToken: String? = null,
    ): OAuthTokens {
        val json = JSONObject(body)
        val access = json.optString("access_token")
        val refresh = json.optString("refresh_token").ifBlank { previousRefreshToken.orEmpty() }
        val expiresIn = json.optLong("expires_in", -1L)
        if (access.isBlank() || refresh.isBlank() || expiresIn <= 0L) {
            throw XaiAuthException("xAI returned an invalid OAuth token response.")
        }
        return OAuthTokens(
            accessToken = access,
            refreshToken = refresh,
            expiresAtEpochSeconds = nowEpochSeconds + expiresIn,
        )
    }

    fun parseError(body: String): String? {
        return runCatching {
            val json = JSONObject(body)
            json.optString("error").ifBlank {
                json.optJSONObject("error")?.optString("message").orEmpty()
            }.ifBlank { json.optString("error_description") }
                .ifBlank { json.optString("message") }
                .ifBlank { null }
        }.getOrNull()
    }

    fun classifyPollResponse(response: FormHttpResponse, nowEpochSeconds: Long): DevicePollOutcome {
        if (response.isSuccessful) {
            return runCatching {
                DevicePollOutcome.Success(parseTokens(response.body, nowEpochSeconds))
            }.getOrElse {
                DevicePollOutcome.Failed(it.message ?: "xAI device token exchange failed")
            }
        }
        return when (parseError(response.body)) {
            "authorization_pending" -> DevicePollOutcome.Pending
            "slow_down" -> DevicePollOutcome.SlowDown
            "access_denied", "authorization_denied" -> DevicePollOutcome.Denied()
            "expired_token" -> DevicePollOutcome.Expired()
            else -> DevicePollOutcome.Failed(
                parseError(response.body)?.let { "xAI device token exchange failed: $it" }
                    ?: "xAI device token exchange failed (${response.statusCode}).",
            )
        }
    }
}
