package org.s22ihome.strava

import java.io.IOException

/** What we hand Strava for one ride. */
data class RideUpload(
    /** Stable per-ride id; Strava uses it to reject accidental double uploads. */
    val externalId: String,
    val fitBytes: ByteArray,
    val name: String,
    val description: String,
)

/** Result of one upload step. */
sealed interface UploadOutcome {
    /** Strava accepted the file and is still processing it. Poll again with [uploadId]. */
    data class Processing(val uploadId: Long) : UploadOutcome

    data class Done(val activityId: Long) : UploadOutcome

    /** Strava already has this ride (same external_id or identical data). Treated as success. */
    data class Duplicate(val activityId: Long?) : UploadOutcome

    /** Worth retrying later: offline, 429 rate limit, 5xx. */
    data class RetryLater(val reason: String, val retryAfterSeconds: Long? = null) : UploadOutcome

    /** Retrying will not help (bad file, permission removed). */
    data class Rejected(val reason: String) : UploadOutcome
}

/**
 * Talks to `POST /api/v3/uploads` and `GET /api/v3/uploads/{id}`.
 * Uploads are asynchronous on Strava's side: the POST returns an upload id, and the
 * activity id appears once processing finishes (usually a few seconds).
 */
class StravaUploader(
    private val auth: StravaAuth,
    private val http: HttpTransport,
    private val baseUrl: String = "https://www.strava.com/api/v3",
) {

    fun upload(ride: RideUpload): UploadOutcome {
        val token = try {
            auth.accessToken()
        } catch (e: StravaAuthException) {
            return authFailure(e)
        } catch (e: IOException) {
            return UploadOutcome.RetryLater("Network: ${e.message}")
        }
        val body = Multipart()
            .field("data_type", "fit")
            .field("trainer", "1")
            .field("name", ride.name)
            .field("description", ride.description)
            .field("external_id", ride.externalId)
            .file("file", ride.externalId, "application/octet-stream", ride.fitBytes)
        val resp = try {
            http.execute(
                HttpRequest(
                    "POST", "$baseUrl/uploads",
                    mapOf("Authorization" to "Bearer $token", "Content-Type" to body.contentType),
                    body.build(),
                ),
            )
        } catch (e: IOException) {
            return UploadOutcome.RetryLater("Network: ${e.message}")
        }
        return interpret(resp)
    }

    fun poll(uploadId: Long): UploadOutcome {
        val token = try {
            auth.accessToken()
        } catch (e: StravaAuthException) {
            return authFailure(e)
        } catch (e: IOException) {
            return UploadOutcome.RetryLater("Network: ${e.message}")
        }
        val resp = try {
            http.execute(HttpRequest("GET", "$baseUrl/uploads/$uploadId", mapOf("Authorization" to "Bearer $token")))
        } catch (e: IOException) {
            return UploadOutcome.RetryLater("Network: ${e.message}")
        }
        return interpret(resp)
    }

    private fun authFailure(e: StravaAuthException): UploadOutcome =
        when (e.httpCode) {
            null, 400, 401, 403 -> UploadOutcome.RetryLater("Strava not connected: ${e.message}")
            else -> UploadOutcome.RetryLater("Strava auth error: ${e.message}")
        }

    internal fun interpret(resp: HttpResponse): UploadOutcome {
        if (resp.code == 429) {
            return UploadOutcome.RetryLater("Strava rate limit reached", retryAfterSeconds = 15 * 60)
        }
        if (resp.code >= 500) return UploadOutcome.RetryLater("Strava server error (HTTP ${resp.code})")
        if (resp.code == 401) return UploadOutcome.RetryLater("Strava token rejected (HTTP 401)")

        val m = try {
            Json.parseObject(resp.body)
        } catch (e: JsonException) {
            return if (resp.isSuccess) UploadOutcome.RetryLater("Unreadable Strava response")
            else UploadOutcome.Rejected("HTTP ${resp.code}: ${resp.body.take(200)}")
        }

        val error = m.string("error")
        val activityId = m.long("activity_id")
        val uploadId = m.long("id")

        if (!error.isNullOrBlank()) {
            DUPLICATE.find(error)?.let { return UploadOutcome.Duplicate(it.groupValues[1].toLongOrNull()) }
            if (error.contains("duplicate", ignoreCase = true)) return UploadOutcome.Duplicate(null)
            return UploadOutcome.Rejected(error)
        }
        if (!resp.isSuccess) {
            val msg = m.string("message") ?: "HTTP ${resp.code}"
            return UploadOutcome.Rejected(msg)
        }
        if (activityId != null) return UploadOutcome.Done(activityId)
        if (uploadId != null) return UploadOutcome.Processing(uploadId)
        return UploadOutcome.RetryLater("Strava response had no upload id")
    }

    private companion object {
        val DUPLICATE = Regex("duplicate of .*?activity\\D*(\\d+)", RegexOption.IGNORE_CASE)
    }
}
