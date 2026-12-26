package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.auth.DeviceCodeChallenge
import com.grokbookreader.app.auth.DevicePollOutcome
import com.grokbookreader.app.auth.EpochClock
import com.grokbookreader.app.auth.FormHttpClient
import com.grokbookreader.app.auth.FormHttpResponse
import com.grokbookreader.app.auth.InMemoryOAuthTokenStore
import com.grokbookreader.app.auth.OAuthJson
import com.grokbookreader.app.auth.OAuthTokens
import com.grokbookreader.app.auth.PollSleeper
import com.grokbookreader.app.auth.XaiAuthException
import com.grokbookreader.app.auth.XaiOAuthClient
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger

class OAuthDeviceCodeTest {
    @Test
    fun classifyPendingSlowDownDeniedExpiredAndSuccess() {
        val now = 1_700_000_000L
        assertThat(
            OAuthJson.classifyPollResponse(
                FormHttpResponse(400, """{"error":"authorization_pending"}"""),
                now,
            ),
        ).isEqualTo(DevicePollOutcome.Pending)
        assertThat(
            OAuthJson.classifyPollResponse(
                FormHttpResponse(400, """{"error":"slow_down"}"""),
                now,
            ),
        ).isEqualTo(DevicePollOutcome.SlowDown)
        assertThat(
            OAuthJson.classifyPollResponse(
                FormHttpResponse(400, """{"error":"access_denied"}"""),
                now,
            ),
        ).isEqualTo(DevicePollOutcome.Denied())
        assertThat(
            OAuthJson.classifyPollResponse(
                FormHttpResponse(400, """{"error":"expired_token"}"""),
                now,
            ),
        ).isEqualTo(DevicePollOutcome.Expired())

        val success = OAuthJson.classifyPollResponse(
            FormHttpResponse(
                200,
                """{"access_token":"access","refresh_token":"refresh","expires_in":3600}""",
            ),
            now,
        )
        assertThat(success).isInstanceOf(DevicePollOutcome.Success::class.java)
        val tokens = (success as DevicePollOutcome.Success).tokens
        assertThat(tokens.accessToken).isEqualTo("access")
        assertThat(tokens.refreshToken).isEqualTo("refresh")
        assertThat(tokens.expiresAtEpochSeconds).isEqualTo(now + 3600)
    }

    @Test
    fun pollKeepsGoingOnAuthorizationPendingThenSucceeds() = runTest {
        val clock = MutableClock(1_000L)
        val http = ScriptedFormClient(
            tokenResponses = mutableListOf(
                FormHttpResponse(400, """{"error":"authorization_pending"}"""),
                FormHttpResponse(400, """{"error":"authorization_pending"}"""),
                FormHttpResponse(200, tokenJson("access-1", "refresh-1", 3600)),
            ),
        )
        val store = InMemoryOAuthTokenStore()
        val client = client(http, store, clock)
        val tokens = client.pollForTokens("client", challenge())
        assertThat(tokens.accessToken).isEqualTo("access-1")
        assertThat(store.load()?.refreshToken).isEqualTo("refresh-1")
        assertThat(http.tokenCalls.get()).isEqualTo(3)
    }

    @Test
    fun slowDownAddsFiveSecondsToInterval() = runTest {
        val clock = MutableClock(1_000L)
        val sleeps = mutableListOf<Long>()
        val http = ScriptedFormClient(
            tokenResponses = mutableListOf(
                FormHttpResponse(400, """{"error":"slow_down"}"""),
                FormHttpResponse(200, tokenJson("access-2", "refresh-2", 1800)),
            ),
        )
        val client = XaiOAuthClient(
            http = http,
            tokenStore = InMemoryOAuthTokenStore(),
            clock = clock,
            sleeper = PollSleeper { seconds ->
                sleeps += seconds
                clock.now += seconds
            },
        )
        client.pollForTokens("client", challenge(intervalSeconds = 5))
        assertThat(sleeps).containsExactly(5L, 10L).inOrder()
    }

    @Test
    fun accessDeniedStopsPolling() = runTest {
        val clock = MutableClock(1_000L)
        val http = ScriptedFormClient(
            tokenResponses = mutableListOf(
                FormHttpResponse(400, """{"error":"access_denied"}"""),
            ),
        )
        val client = client(http, InMemoryOAuthTokenStore(), clock)
        val error = runCatching { client.pollForTokens("client", challenge()) }.exceptionOrNull()
        assertThat(error).isInstanceOf(XaiAuthException::class.java)
        assertThat(error?.message).isEqualTo("Authorization denied")
    }

    @Test
    fun expiredTokenStopsPolling() = runTest {
        val clock = MutableClock(1_000L)
        val http = ScriptedFormClient(
            tokenResponses = mutableListOf(
                FormHttpResponse(400, """{"error":"expired_token"}"""),
            ),
        )
        val client = client(http, InMemoryOAuthTokenStore(), clock)
        val error = runCatching { client.pollForTokens("client", challenge()) }.exceptionOrNull()
        assertThat(error).isInstanceOf(XaiAuthException::class.java)
        assertThat(error?.message).isEqualTo("Authorization code expired, please try again")
    }

    @Test
    fun successfulPollPersistsExpiry() = runTest {
        val clock = MutableClock(5_000L)
        val store = InMemoryOAuthTokenStore()
        val http = ScriptedFormClient(
            tokenResponses = mutableListOf(
                FormHttpResponse(200, tokenJson("access-ok", "refresh-ok", 1200)),
            ),
        )
        val tokens = client(http, store, clock).pollForTokens("client", challenge())
        assertThat(tokens.expiresAtEpochSeconds).isEqualTo(5_005L + 1200L)
        assertThat(store.load()).isEqualTo(tokens)
    }

    @Test
    fun mutexRefreshRunsOnceForConcurrentCallersAndRotatesRefreshToken() = runTest {
        val clock = MutableClock(10_000L)
        val store = InMemoryOAuthTokenStore(
            OAuthTokens("old-access", "old-refresh", expiresAtEpochSeconds = 10_030L),
        )
        val refreshCalls = AtomicInteger(0)
        val http = FormHttpClient { url, fields ->
            if (fields["grant_type"] == "refresh_token") {
                refreshCalls.incrementAndGet()
                Thread.sleep(80)
                FormHttpResponse(200, tokenJson("new-access", "new-refresh", 3600))
            } else {
                FormHttpResponse(500, """{"error":"unexpected"}""")
            }
        }
        val client = client(http, store, clock)
        val first = async { client.getValidAccessToken("client") }
        val second = async { client.getValidAccessToken("client") }
        assertThat(first.await()).isEqualTo("new-access")
        assertThat(second.await()).isEqualTo("new-access")
        assertThat(refreshCalls.get()).isEqualTo(1)
        assertThat(store.load()?.refreshToken).isEqualTo("new-refresh")
        assertThat(store.load()?.accessToken).isEqualTo("new-access")
    }

    @Test
    fun validCachedTokenSkipsRefresh() = runTest {
        val clock = MutableClock(10_000L)
        val store = InMemoryOAuthTokenStore(
            OAuthTokens("cached-access", "cached-refresh", expiresAtEpochSeconds = 10_000L + 120L),
        )
        val http = FormHttpClient { _, _ -> error("Refresh should not run") }
        val token = client(http, store, clock).getValidAccessToken("client")
        assertThat(token).isEqualTo("cached-access")
    }

    @Test
    fun transientUnknownHostDuringPollingIsRetriedUntilNetworkRecovers() = runTest {
        val clock = MutableClock(1_000L)
        val statuses = mutableListOf<String>()
        val calls = AtomicInteger(0)
        val http = FormHttpClient { _, _ ->
            when (calls.incrementAndGet()) {
                1 -> throw UnknownHostException("Unable to resolve host \"auth.x.ai\"")
                2 -> throw SocketTimeoutException("timeout")
                3 -> throw ConnectException("failed to connect")
                else -> FormHttpResponse(200, tokenJson("access-net", "refresh-net", 3600))
            }
        }
        val store = InMemoryOAuthTokenStore()
        val tokens = client(http, store, clock).pollForTokens(
            clientId = "client",
            challenge = challenge(),
            onStatus = { statuses += it },
        )
        assertThat(tokens.accessToken).isEqualTo("access-net")
        assertThat(store.load()?.refreshToken).isEqualTo("refresh-net")
        assertThat(calls.get()).isEqualTo(4)
        assertThat(statuses).contains(XaiOAuthClient.WAITING_FOR_NETWORK)
    }

    @Test
    fun refreshFailureAsksUserToSignInAgain() = runTest {
        val clock = MutableClock(10_000L)
        val store = InMemoryOAuthTokenStore(
            OAuthTokens("old-access", "old-refresh", expiresAtEpochSeconds = 10_010L),
        )
        val http = FormHttpClient { _, _ ->
            FormHttpResponse(400, """{"error":"invalid_grant"}""")
        }
        val error = runCatching { client(http, store, clock).getValidAccessToken("client") }.exceptionOrNull()
        assertThat(error).isInstanceOf(XaiAuthException::class.java)
        assertThat(error?.message).contains("Sign in again")
    }

    private fun client(
        http: FormHttpClient,
        store: InMemoryOAuthTokenStore,
        clock: MutableClock,
    ) = XaiOAuthClient(
        http = http,
        tokenStore = store,
        clock = clock,
        sleeper = PollSleeper { seconds -> clock.now += seconds },
    )

    private fun challenge(intervalSeconds: Long = 5L) = DeviceCodeChallenge(
        deviceCode = "device",
        userCode = "ABCD-EFGH",
        verificationUri = "https://auth.x.ai/device",
        verificationUriComplete = "https://auth.x.ai/device?user_code=ABCD-EFGH",
        expiresInSeconds = 60L,
        intervalSeconds = intervalSeconds,
    )

    private fun tokenJson(access: String, refresh: String, expiresIn: Int) =
        """{"access_token":"$access","refresh_token":"$refresh","expires_in":$expiresIn}"""

    private class MutableClock(var now: Long) : EpochClock {
        override fun nowEpochSeconds(): Long = now
    }

    private class ScriptedFormClient(
        private val tokenResponses: MutableList<FormHttpResponse>,
    ) : FormHttpClient {
        val tokenCalls = AtomicInteger(0)

        override fun postForm(url: String, fields: Map<String, String>): FormHttpResponse {
            tokenCalls.incrementAndGet()
            return tokenResponses.removeFirst()
        }
    }
}
