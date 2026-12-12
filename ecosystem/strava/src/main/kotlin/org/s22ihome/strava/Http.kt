package org.s22ihome.strava

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

/** A single HTTP exchange. Abstracted so tests can fake Strava without a network. */
interface HttpTransport {
    @Throws(IOException::class)
    fun execute(request: HttpRequest): HttpResponse
}

class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
)

class HttpResponse(val code: Int, val body: String, val headers: Map<String, String> = emptyMap()) {
    val isSuccess get() = code in 200..299
}

/**
 * JDK-only transport. Works unchanged on Android (HttpURLConnection is the platform client),
 * which keeps this module free of OkHttp and its minSdk constraints.
 */
class UrlConnectionTransport(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 60_000,
) : HttpTransport {
    override fun execute(request: HttpRequest): HttpResponse {
        val conn = URL(request.url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = request.method
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.instanceFollowRedirects = false
            request.headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (request.body != null) {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(request.body.size)
                conn.outputStream.use { it.write(request.body) }
            }
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            val headers = conn.headerFields
                .filterKeys { it != null }
                .mapKeys { it.key.lowercase() }
                .mapValues { it.value.joinToString(",") }
            return HttpResponse(code, text, headers)
        } finally {
            conn.disconnect()
        }
    }
}

internal fun formBody(params: Map<String, String>): ByteArray =
    params.entries.joinToString("&") { (k, v) ->
        URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
    }.toByteArray(Charsets.UTF_8)

/** multipart/form-data builder for the upload endpoint. */
internal class Multipart(val boundary: String = "s22ihome-" + UUID.randomUUID().toString()) {
    private val out = ByteArrayOutputStream()

    val contentType get() = "multipart/form-data; boundary=$boundary"

    fun field(name: String, value: String): Multipart {
        write("--$boundary\r\n")
        write("Content-Disposition: form-data; name=\"$name\"\r\n\r\n")
        write(value)
        write("\r\n")
        return this
    }

    fun file(name: String, filename: String, contentType: String, bytes: ByteArray): Multipart {
        write("--$boundary\r\n")
        write("Content-Disposition: form-data; name=\"$name\"; filename=\"$filename\"\r\n")
        write("Content-Type: $contentType\r\n\r\n")
        out.write(bytes)
        write("\r\n")
        return this
    }

    fun build(): ByteArray {
        write("--$boundary--\r\n")
        return out.toByteArray()
    }

    private fun write(s: String) = out.write(s.toByteArray(Charsets.UTF_8))
}
