package org.s22ihome.strava

import java.io.File
import java.net.URLEncoder
import java.security.SecureRandom

/**
 * Your own Strava API application (https://www.strava.com/settings/api).
 * Set "Authorization Callback Domain" to `localhost` there: the console catches the redirect
 * itself with [OAuthCallbackServer], so no web server or custom URL scheme is needed.
 */
data class StravaCredentials(
    val clientId: String,
    val clientSecret: String,
    val callbackPort: Int = DEFAULT_CALLBACK_PORT,
) {
    val redirectUri get() = "http://localhost:$callbackPort/strava/callback"
    val isConfigured get() = clientId.isNotBlank() && clientSecret.isNotBlank()

    companion object {
        const val DEFAULT_CALLBACK_PORT = 8765
    }
}

data class StravaTokens(
    val accessToken: String,
    val refreshToken: String,
    /** Epoch seconds. */
    val expiresAt: Long,
    val athleteId: Long? = null,
    val athleteName: String? = null,
    val scope: String? = null,
)

interface TokenStore {
    fun load(): StravaTokens?
    fun save(tokens: StravaTokens?)
}

/** Stores tokens as JSON in a file. On Android, pass a file under `Context.filesDir` (app-private). */
class FileTokenStore(private val file: File) : TokenStore {
    override fun load(): StravaTokens? = try {
        if (!file.exists()) null else Json.parseObject(file.readText()).let { m ->
            StravaTokens(
                accessToken = m.string("access_token") ?: return null,
                refreshToken = m.string("refresh_token") ?: return null,
                expiresAt = m.long("expires_at") ?: 0,
                athleteId = m.long("athlete_id"),
                athleteName = m.string("athlete_name"),
                scope = m.string("scope"),
            )
        }
    } catch (e: JsonException) {
        null
    }

    override fun save(tokens: StravaTokens?) {
        if (tokens == null) {
            file.delete()
            return
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(
            Json.write(
                mapOf(
                    "access_token" to tokens.accessToken,
                    "refresh_token" to tokens.refreshToken,
                    "expires_at" to tokens.expiresAt,
                    "athlete_id" to tokens.athleteId,
                    "athlete_name" to tokens.athleteName,
                    "scope" to tokens.scope,
                ),
            ),
        )
        if (!tmp.renameTo(file)) {
            file.writeText(tmp.readText())
            tmp.delete()
        }
    }
}

class StravaAuthException(message: String, val httpCode: Int? = null) : Exception(message)

/**
 * OAuth 2 authorization-code flow against Strava, plus transparent token refresh.
 * Strava access tokens last 6 hours; refresh tokens can rotate, so every refresh response
 * is persisted in full.
 */
class StravaAuth(
    private val credentials: () -> StravaCredentials,
    private val store: TokenStore,
    private val http: HttpTransport,
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private val lock = Any()

    val isConnected: Boolean get() = store.load() != null
    val athleteName: String? get() = store.load()?.athleteName

    fun newState(): String {
        val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun authorizeUrl(state: String): String {
        val c = credentials()
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        return "$AUTHORIZE_URL?client_id=${enc(c.clientId)}" +
            "&redirect_uri=${enc(c.redirectUri)}" +
            "&response_type=code" +
            "&approval_prompt=auto" +
            "&scope=${enc(SCOPES)}" +
            "&state=${enc(state)}"
    }

    /** Exchanges the `code` from the redirect for tokens and stores them. */
    fun completeAuthorization(code: String, grantedScope: String?): StravaTokens {
        if (grantedScope != null && !grantedScope.split(',').contains(REQUIRED_SCOPE)) {
            throw StravaAuthException(
                "Strava permission \"Upload your activities\" was not granted. Connect again and leave it ticked.",
            )
        }
        val c = credentials()
        val tokens = tokenRequest(
            mapOf(
                "client_id" to c.clientId,
                "client_secret" to c.clientSecret,
                "code" to code,
                "grant_type" to "authorization_code",
            ),
            previous = null,
        ).copy(scope = grantedScope)
        store.save(tokens)
        return tokens
    }

    /** A valid access token, refreshing it first if it expires within five minutes. */
    fun accessToken(): String = synchronized(lock) {
        val current = store.load() ?: throw StravaAuthException("Not connected to Strava")
        if (current.expiresAt - nowSeconds() > REFRESH_MARGIN_SECONDS) return current.accessToken
        val c = credentials()
        val refreshed = try {
            tokenRequest(
                mapOf(
                    "client_id" to c.clientId,
                    "client_secret" to c.clientSecret,
                    "refresh_token" to current.refreshToken,
                    "grant_type" to "refresh_token",
                ),
                previous = current,
            )
        } catch (e: StravaAuthException) {
            // 400/401 on refresh means the user revoked access or the app credentials changed.
            if (e.httpCode == 400 || e.httpCode == 401) store.save(null)
            throw e
        }
        store.save(refreshed)
        refreshed.accessToken
    }

    /** Revokes the token on Strava (best effort) and forgets it locally. */
    fun disconnect() {
        val current = store.load()
        store.save(null)
        if (current != null) {
            runCatching {
                http.execute(
                    HttpRequest(
                        "POST", DEAUTHORIZE_URL,
                        mapOf("Content-Type" to FORM),
                        formBody(mapOf("access_token" to current.accessToken)),
                    ),
                )
            }
        }
    }

    private fun tokenRequest(params: Map<String, String>, previous: StravaTokens?): StravaTokens {
        val resp = http.execute(HttpRequest("POST", TOKEN_URL, mapOf("Content-Type" to FORM), formBody(params)))
        if (!resp.isSuccess) {
            throw StravaAuthException("Strava token request failed (HTTP ${resp.code}): ${resp.body.take(200)}", resp.code)
        }
        val m = Json.parseObject(resp.body)
        val athlete = m.obj("athlete")
        val name = athlete?.let {
            listOfNotNull(it.string("firstname"), it.string("lastname")).joinToString(" ").ifBlank { null }
        }
        return StravaTokens(
            accessToken = m.string("access_token") ?: throw StravaAuthException("No access_token in response"),
            refreshToken = m.string("refresh_token") ?: previous?.refreshToken
                ?: throw StravaAuthException("No refresh_token in response"),
            expiresAt = m.long("expires_at") ?: (nowSeconds() + (m.long("expires_in") ?: 0)),
            athleteId = athlete?.long("id") ?: previous?.athleteId,
            athleteName = name ?: previous?.athleteName,
            scope = previous?.scope,
        )
    }

    companion object {
        const val AUTHORIZE_URL = "https://www.strava.com/oauth/authorize"
        const val TOKEN_URL = "https://www.strava.com/oauth/token"
        const val DEAUTHORIZE_URL = "https://www.strava.com/oauth/deauthorize"
        const val REQUIRED_SCOPE = "activity:write"
        const val SCOPES = "read,activity:write"
        private const val REFRESH_MARGIN_SECONDS = 300
        private const val FORM = "application/x-www-form-urlencoded"
    }
}
