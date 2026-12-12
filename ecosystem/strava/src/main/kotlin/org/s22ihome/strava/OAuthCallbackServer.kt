package org.s22ihome.strava

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URLDecoder

/**
 * Catches Strava's OAuth redirect on the console itself.
 *
 * The browser on the bike is sent to strava.com; after the user approves, Strava redirects to
 * `http://localhost:<port>/strava/callback?code=…&scope=…&state=…`, which lands here. Bound to
 * loopback only, so nothing else on the network can reach it, and it serves one request.
 */
class OAuthCallbackServer(
    private val port: Int = StravaCredentials.DEFAULT_CALLBACK_PORT,
) : Closeable {

    sealed interface Result {
        data class Code(val code: String, val scope: String?) : Result
        data class Denied(val error: String) : Result
        data object TimedOut : Result
    }

    @Volatile private var socket: ServerSocket? = null

    /** Blocks until the redirect arrives (or [timeoutMs] passes). Ignores requests with the wrong state. */
    fun await(expectedState: String, timeoutMs: Int = 5 * 60_000): Result {
        val server = ServerSocket(port, 4, InetAddress.getByName("127.0.0.1"))
        socket = server
        val deadline = System.currentTimeMillis() + timeoutMs
        server.use {
            while (true) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) return Result.TimedOut
                server.soTimeout = remaining.toInt()
                val client = try {
                    server.accept()
                } catch (e: SocketTimeoutException) {
                    return Result.TimedOut
                } catch (e: SocketException) {
                    return Result.TimedOut // closed by close()
                }
                client.use { c ->
                    c.soTimeout = 5_000
                    val requestLine = c.getInputStream().bufferedReader().readLine() ?: return@use
                    val target = requestLine.split(' ').getOrNull(1) ?: return@use
                    val params = parseQuery(target.substringAfter('?', ""))
                    val out = c.getOutputStream()
                    if (!target.startsWith(CALLBACK_PATH) || params["state"] != expectedState) {
                        out.write(response(404, "Not found").toByteArray())
                        return@use
                    }
                    val error = params["error"]
                    val code = params["code"]
                    return if (error != null || code == null) {
                        out.write(response(200, page("Strava was not connected", "You can close this tab.")).toByteArray())
                        Result.Denied(error ?: "no code")
                    } else {
                        out.write(response(200, page("Strava connected", "Rides will upload automatically. You can close this tab.")).toByteArray())
                        Result.Code(code, params["scope"])
                    }
                }
            }
        }
    }

    override fun close() {
        socket?.close()
    }

    private fun response(status: Int, body: String) =
        "HTTP/1.1 $status ${if (status == 200) "OK" else "Not Found"}\r\n" +
            "Content-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${body.toByteArray().size}\r\n" +
            "Connection: close\r\n\r\n" + body

    private fun page(title: String, text: String) =
        "<!doctype html><meta name=viewport content='width=device-width'>" +
            "<body style='font-family:sans-serif;background:#111;color:#eee;display:grid;place-items:center;height:90vh'>" +
            "<div style='text-align:center'><h1>$title</h1><p>$text</p></div>"

    companion object {
        const val CALLBACK_PATH = "/strava/callback"

        internal fun parseQuery(q: String): Map<String, String> =
            q.split('&').filter { it.isNotEmpty() }.associate {
                val k = it.substringBefore('=')
                val v = it.substringAfter('=', "")
                URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
            }
    }
}
