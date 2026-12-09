package com.nuvio.tv.core.server

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import org.json.JSONObject

/**
 * Takes a WireGuard `.conf` from a phone on the same network, since typing one with a remote is
 * not practical. It runs only while the TV shows its QR code, and only answers under [token],
 * a random path the QR code carries, so nothing else on the network can send the TV a tunnel.
 */
class WireGuardConfigServer(
    private val context: Context,
    private val token: String,
    /** Saves the file; returns null once saved, else why it was refused, for the phone to show. */
    private val onConfigReceived: (String) -> String?,
    private val logoProvider: () -> ByteArray?,
    port: Int
) : NanoHTTPD(port) {

    override fun serve(session: IHTTPSession): Response {
        val base = "/$token"
        return when {
            session.method == Method.GET && (session.uri == base || session.uri == "$base/") -> newFixedLengthResponse(
                Response.Status.OK,
                "text/html; charset=utf-8",
                WireGuardWebPage.html(context, "$base/api/config")
            )
            session.method == Method.GET && session.uri == "/logo.png" -> serveLogo()
            session.method == Method.POST && session.uri == "$base/api/config" -> handleConfig(session)
            else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found")
        }
    }

    private fun serveLogo(): Response {
        val bytes = logoProvider() ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found")
        return newFixedLengthResponse(Response.Status.OK, "image/png", ByteArrayInputStream(bytes), bytes.size.toLong())
    }

    private fun handleConfig(session: IHTTPSession): Response {
        val length = session.headers["content-length"]?.toLongOrNull()
        if (length == null || length <= 0 || length > MAX_BYTES) {
            return json(Response.Status.BAD_REQUEST, JSONObject().put("error", "invalid"))
        }
        val bytes = ByteArray(length.toInt())
        var offset = 0
        while (offset < bytes.size) {
            val read = session.inputStream.read(bytes, offset, bytes.size - offset)
            if (read <= 0) break
            offset += read
        }
        if (offset != bytes.size) return json(Response.Status.BAD_REQUEST, JSONObject().put("error", "invalid"))
        val refused = onConfigReceived(String(bytes, StandardCharsets.UTF_8))
        return if (refused == null) {
            json(Response.Status.OK, JSONObject().put("status", "saved"))
        } else {
            json(Response.Status.BAD_REQUEST, JSONObject().put("error", refused))
        }
    }

    private fun json(status: Response.Status, body: JSONObject): Response =
        newFixedLengthResponse(status, "application/json; charset=utf-8", body.toString())

    companion object {
        /** A WireGuard file is well under a kilobyte; this leaves room for many peers and comments. */
        private const val MAX_BYTES = 16L * 1024L

        fun startOnAvailablePort(
            context: Context,
            token: String,
            onConfigReceived: (String) -> String?,
            logoProvider: () -> ByteArray?,
            startPort: Int = 8104,
            maxAttempts: Int = 10
        ): WireGuardConfigServer? {
            for (port in startPort until startPort + maxAttempts) {
                val server = WireGuardConfigServer(context, token, onConfigReceived, logoProvider, port)
                if (runCatching { server.start(SOCKET_READ_TIMEOUT, false) }.isSuccess) return server
            }
            return null
        }
    }
}
