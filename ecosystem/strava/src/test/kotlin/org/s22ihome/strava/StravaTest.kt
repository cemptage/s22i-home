package org.s22ihome.strava

import com.google.common.truth.Truth.assertThat
import com.nettarion.hyperborea.core.model.RideSummary
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.TimeZone
import kotlin.concurrent.thread

/** Scripted stand-in for Strava. */
class FakeHttp : HttpTransport {
    val requests = mutableListOf<HttpRequest>()
    private val responses = ArrayDeque<(HttpRequest) -> HttpResponse>()

    fun reply(code: Int, body: String) = apply { responses.addLast { HttpResponse(code, body) } }
    fun fail() = apply { responses.addLast { throw IOException("offline") } }

    override fun execute(request: HttpRequest): HttpResponse {
        requests += request
        val next = responses.removeFirstOrNull() ?: error("Unexpected request ${request.method} ${request.url}")
        return next(request)
    }
}

class MemoryTokenStore(var tokens: StravaTokens? = null) : TokenStore {
    override fun load() = tokens
    override fun save(tokens: StravaTokens?) { this.tokens = tokens }
}

class MemoryLedger : UploadLedger {
    val map = LinkedHashMap<Long, LedgerEntry>()
    override fun get(rideId: Long) = map[rideId]
    override fun put(entry: LedgerEntry) { map[entry.rideId] = entry }
    override fun all() = map.values.toList()
}

private const val NOW = 1_800_000_000L
private val creds = StravaCredentials("123", "secret")
private fun validTokens(expiresAt: Long = NOW + 3600) = StravaTokens("acc", "ref", expiresAt, 7, "Sam Rider")

class JsonTest {
    @Test fun roundTrip() {
        val text = """{"a":1,"b":[true,null,"x\n\"y\""],"c":{"d":-2.55e1},"e":"é"}"""
        val parsed = Json.parseObject(text)
        assertThat(parsed["a"]).isEqualTo(1L)
        assertThat((parsed["c"] as Map<*, *>)["d"]).isEqualTo(-25.5)
        assertThat(parsed["e"]).isEqualTo("é")
        assertThat(Json.parse(Json.write(parsed))).isEqualTo(parsed)
    }

    @Test(expected = JsonException::class) fun rejectsGarbage() {
        Json.parse("{\"a\":}")
    }
}

class StravaAuthTest {
    @Test fun authorizeUrlRequestsUploadScopeAndLocalRedirect() {
        val auth = StravaAuth({ creds }, MemoryTokenStore(), FakeHttp()) { NOW }
        val url = auth.authorizeUrl("st8")
        assertThat(url).startsWith("https://www.strava.com/oauth/authorize?client_id=123")
        assertThat(url).contains("scope=read%2Cactivity%3Awrite")
        assertThat(url).contains("redirect_uri=http%3A%2F%2Flocalhost%3A8765%2Fstrava%2Fcallback")
        assertThat(url).contains("state=st8")
    }

    @Test fun exchangesCodeAndStoresAthlete() {
        val store = MemoryTokenStore()
        val http = FakeHttp().reply(
            200,
            """{"access_token":"A","refresh_token":"R","expires_at":${NOW + 21600},"athlete":{"id":42,"firstname":"Sam","lastname":"Rider"}}""",
        )
        val auth = StravaAuth({ creds }, store, http) { NOW }
        auth.completeAuthorization("thecode", "read,activity:write")
        assertThat(store.tokens).isEqualTo(StravaTokens("A", "R", NOW + 21600, 42, "Sam Rider", "read,activity:write"))
        assertThat(String(http.requests.single().body!!)).contains("grant_type=authorization_code")
    }

    @Test fun refusesWhenUploadScopeUnticked() {
        val auth = StravaAuth({ creds }, MemoryTokenStore(), FakeHttp()) { NOW }
        val e = runCatching { auth.completeAuthorization("c", "read") }.exceptionOrNull()
        assertThat(e).isInstanceOf(StravaAuthException::class.java)
    }

    @Test fun usesCachedTokenUntilNearExpiry() {
        val http = FakeHttp()
        val auth = StravaAuth({ creds }, MemoryTokenStore(validTokens()), http) { NOW }
        assertThat(auth.accessToken()).isEqualTo("acc")
        assertThat(http.requests).isEmpty()
    }

    @Test fun refreshesAndKeepsRotatedRefreshToken() {
        val store = MemoryTokenStore(validTokens(expiresAt = NOW + 60))
        val http = FakeHttp().reply(200, """{"access_token":"A2","refresh_token":"R2","expires_at":${NOW + 21600}}""")
        val auth = StravaAuth({ creds }, store, http) { NOW }
        assertThat(auth.accessToken()).isEqualTo("A2")
        assertThat(store.tokens!!.refreshToken).isEqualTo("R2")
        assertThat(store.tokens!!.athleteName).isEqualTo("Sam Rider") // kept from before
    }

    @Test fun revokedRefreshDisconnects() {
        val store = MemoryTokenStore(validTokens(expiresAt = NOW - 1))
        val auth = StravaAuth({ creds }, store, FakeHttp().reply(400, """{"message":"Bad Request"}""")) { NOW }
        assertThat(runCatching { auth.accessToken() }.isFailure).isTrue()
        assertThat(store.tokens).isNull()
    }

    @Test fun fileTokenStoreRoundTrip() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val store = FileTokenStore(java.io.File(dir, "t.json"))
        assertThat(store.load()).isNull()
        store.save(validTokens())
        assertThat(FileTokenStore(java.io.File(dir, "t.json")).load()).isEqualTo(validTokens())
        store.save(null)
        assertThat(store.load()).isNull()
    }
}

class StravaUploaderTest {
    private val ride = RideUpload("s22ihome-1.fit", byteArrayOf(1, 2, 3), "Morning Indoor Ride", "Avg 200 W")
    private fun uploader(http: FakeHttp) =
        StravaUploader(StravaAuth({ creds }, MemoryTokenStore(validTokens()), http) { NOW }, http)

    @Test fun sendsMultipartFitWithTrainerFlag() {
        val http = FakeHttp().reply(201, """{"id":99,"status":"Your activity is still being processed.","error":null,"activity_id":null}""")
        assertThat(uploader(http).upload(ride)).isEqualTo(UploadOutcome.Processing(99))
        val req = http.requests.single()
        assertThat(req.url).isEqualTo("https://www.strava.com/api/v3/uploads")
        assertThat(req.headers["Authorization"]).isEqualTo("Bearer acc")
        val body = String(req.body!!, Charsets.ISO_8859_1)
        assertThat(body).contains("name=\"data_type\"\r\n\r\nfit\r\n")
        assertThat(body).contains("name=\"trainer\"\r\n\r\n1\r\n")
        assertThat(body).contains("name=\"external_id\"\r\n\r\ns22ihome-1.fit\r\n")
        assertThat(body).contains("filename=\"s22ihome-1.fit\"")
    }

    @Test fun interpretsOutcomes() {
        val u = uploader(FakeHttp())
        assertThat(u.interpret(HttpResponse(200, """{"id":1,"activity_id":555,"error":null}""")))
            .isEqualTo(UploadOutcome.Done(555))
        assertThat(u.interpret(HttpResponse(200, """{"id":1,"error":"s22ihome-1.fit duplicate of <a href='/activities/777'>activity 777</a>"}""")))
            .isEqualTo(UploadOutcome.Duplicate(777))
        assertThat(u.interpret(HttpResponse(200, """{"id":1,"error":"Improperly formatted data."}""")))
            .isEqualTo(UploadOutcome.Rejected("Improperly formatted data."))
        assertThat(u.interpret(HttpResponse(429, "{}"))).isInstanceOf(UploadOutcome.RetryLater::class.java)
        assertThat(u.interpret(HttpResponse(503, "oops"))).isInstanceOf(UploadOutcome.RetryLater::class.java)
    }

    @Test fun offlineIsRetryable() {
        assertThat(uploader(FakeHttp().fail()).upload(ride)).isInstanceOf(UploadOutcome.RetryLater::class.java)
    }
}

class StravaSyncTest {
    private var clock = NOW * 1000
    private val ledger = MemoryLedger()
    private val ride = RideUpload("s22ihome-1.fit", byteArrayOf(1), "n", "d")

    @Before fun fastPolls() { StravaSync.POLL_INTERVAL_MS = 0 }

    private fun sync(http: FakeHttp, connected: Boolean = true, rides: Map<Long, RideUpload> = mapOf(1L to ride)) =
        StravaSync(
            StravaUploader(StravaAuth({ creds }, MemoryTokenStore(validTokens()), http) { NOW }, http),
            ledger, { rides[it] }, { connected }, { clock },
        )

    @Test fun uploadsThenPollsToDone() {
        val http = FakeHttp()
            .reply(201, """{"id":99,"error":null,"activity_id":null}""")
            .reply(200, """{"id":99,"error":null,"activity_id":null}""")
            .reply(200, """{"id":99,"error":null,"activity_id":4242}""")
        val s = sync(http)
        s.enqueue(1)
        s.drain()
        assertThat(ledger.map[1]!!.state).isEqualTo(LedgerEntry.State.DONE)
        assertThat(ledger.map[1]!!.activityId).isEqualTo(4242)
    }

    @Test fun waitsWhileDisconnected() {
        val s = sync(FakeHttp(), connected = false)
        s.enqueue(1)
        assertThat(s.drain()).isEmpty()
        assertThat(ledger.map[1]!!.state).isEqualTo(LedgerEntry.State.PENDING)
    }

    @Test fun offlineBacksOffAndRetries() {
        val http = FakeHttp().fail()
        val s = sync(http)
        s.enqueue(1)
        s.drain()
        val e = ledger.map[1]!!
        assertThat(e.state).isEqualTo(LedgerEntry.State.PENDING)
        assertThat(e.attempts).isEqualTo(1)
        assertThat(e.notBefore).isEqualTo(clock + 60_000)

        assertThat(s.drain()).isEmpty() // not due yet, no request made
        clock += 61_000
        http.reply(201, """{"id":5,"activity_id":6,"error":null}""")
        s.drain()
        assertThat(ledger.map[1]!!.state).isEqualTo(LedgerEntry.State.DONE)
    }

    @Test fun rejectedFileFailsAndCanBeRequeued() {
        val http = FakeHttp().reply(200, """{"id":1,"error":"Improperly formatted data."}""")
        val s = sync(http)
        s.enqueue(1)
        s.drain()
        assertThat(ledger.map[1]!!.state).isEqualTo(LedgerEntry.State.FAILED)
        s.enqueue(1)
        assertThat(ledger.map[1]!!.state).isEqualTo(LedgerEntry.State.PENDING)
    }

    @Test fun enqueueDoesNotResetDoneRide() {
        ledger.put(LedgerEntry(1, LedgerEntry.State.DONE, activityId = 9))
        sync(FakeHttp()).enqueue(1)
        assertThat(ledger.map[1]!!.state).isEqualTo(LedgerEntry.State.DONE)
    }

    @Test fun backoffCaps() {
        assertThat(StravaSync.backoffSeconds(1)).isEqualTo(60)
        assertThat(StravaSync.backoffSeconds(3)).isEqualTo(240)
        assertThat(StravaSync.backoffSeconds(20)).isEqualTo(3600)
    }

    @Test fun fileLedgerPersists() {
        val f = java.io.File(kotlin.io.path.createTempDirectory().toFile(), "ledger.json")
        FileUploadLedger(f).put(LedgerEntry(3, LedgerEntry.State.PROCESSING, uploadId = 8, message = "x\"y"))
        assertThat(FileUploadLedger(f).get(3)).isEqualTo(LedgerEntry(3, LedgerEntry.State.PROCESSING, uploadId = 8, message = "x\"y"))
    }
}

class OAuthCallbackServerTest {
    @Test fun capturesCodeAndIgnoresWrongState() {
        val port = java.net.ServerSocket(0).use { it.localPort }
        val server = OAuthCallbackServer(port)
        var result: OAuthCallbackServer.Result? = null
        val t = thread { result = server.await("good", timeoutMs = 10_000) }
        fun get(path: String): Int {
            repeat(50) {
                try {
                    val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
                    return c.responseCode.also { c.disconnect() }
                } catch (e: java.net.ConnectException) { Thread.sleep(50) }
            }
            error("server never started")
        }
        assertThat(get("/strava/callback?state=bad&code=x")).isEqualTo(404)
        assertThat(get("/strava/callback?state=good&code=abc&scope=read,activity:write")).isEqualTo(200)
        t.join(5_000)
        assertThat(result).isEqualTo(OAuthCallbackServer.Result.Code("abc", "read,activity:write"))
    }
}

class RideUploadFactoryTest {
    @Test fun buildsFitAndText() {
        val summary = RideSummary(
            profileId = 1, startedAt = 1_765_000_000_000, durationSeconds = 1800, distanceKm = 15f, calories = 300,
            avgPower = 180, normalizedPower = 195, avgCadence = 85, avgIncline = 2.04f, trainingStressScore = 41.6f,
        )
        val up = RideUploadFactory.create(summary, emptyList(), null, timeZone = TimeZone.getTimeZone("UTC"))
        // 1_765_000_000 s = 2025-12-06 05:46 UTC
        assertThat(up.name).isEqualTo("Morning Indoor Ride")
        assertThat(up.description).isEqualTo("Avg 180 W · NP 195 W · 85 rpm · incline 2.0% · TSS 42\nRidden on NordicTrack S22i")
        assertThat(up.externalId).isEqualTo("s22ihome-1765000000000.fit")
        // FIT header: 14-byte header with ".FIT" signature at bytes 8..11
        assertThat(String(up.fitBytes.copyOfRange(8, 12), Charsets.US_ASCII)).isEqualTo(".FIT")
    }
}
