package com.evofactory.hal

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.NetworkCapabilities
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress

private const val EditorPort = 8765
private const val EditorMaxBytes = 4 * 1024 * 1024
internal val editorWorker = Dispatchers.Default.limitedParallelism(2)

/** Bound simultaneous socket threads; idle sessions retain no client worker pool. */
internal class EditorRequestRunner(private val limit: Int = 6) : NanoHTTPD.DefaultAsyncRunner() {
    @Synchronized override fun exec(handler: NanoHTTPD.ClientHandler) {
        if (running.size >= limit) handler.close() else super.exec(handler)
    }
}

internal class DashboardEditorServer(
    link: LinkAddress,
    private val context: Context,
    private val api: suspend (String, JSONObject?) -> JSONObject?,
) : NanoHTTPD(link.address.hostAddress, EditorPort) {
    private val address = link.address.hostAddress
    private val localBytes = link.address.address
    private val prefixLength = link.prefixLength
    private val localArtwork = LocalArtwork(context)

    init {
        setAsyncRunner(EditorRequestRunner())
    }

    private fun isLocal(peer: InetAddress): Boolean {
        val bytes = peer.address
        return bytes.size == localBytes.size && bytes.indices.all { index ->
            val bits = (prefixLength - index * 8).coerceIn(0, 8)
            val mask = (0xff shl (8 - bits)) and 0xff
            (bytes[index].toInt() and mask) == (localBytes[index].toInt() and mask)
        }
    }
    val url get() = "http://$address:$listeningPort"
    @Volatile private var closed = false

    fun stopAccepting() { closed = true }

    fun close() {
        closed = true
        stop()
    }

    override fun serve(session: IHTTPSession): Response {
        fun Response.editorHeaders() = apply {
                addHeader("Cache-Control", "no-store")
                addHeader("X-Content-Type-Options", "nosniff")
                addHeader("Content-Security-Policy", "default-src 'self'; img-src 'self' blob:; frame-ancestors 'none'; base-uri 'none'")
                closeConnection(true)
        }
        fun reply(status: Response.Status, message: String, mime: String = "application/json") =
            newFixedLengthResponse(status, "$mime; charset=utf-8", message).editorHeaders()
        fun error(status: Response.Status, message: String) =
            reply(status, JSONObject().put("error", message).toString())

        val headers = session.headers
        val peer = runCatching { InetAddress.getByName(session.remoteIpAddress) }.getOrNull()
        if (closed || peer == null || !isLocal(peer) || headers["host"] != "$address:$listeningPort" ||
            headers["origin"]?.let { it != url } == true ||
            headers["sec-fetch-site"] == "cross-site"
        ) return error(Response.Status.FORBIDDEN, "Open the address shown on the TV.")

        val asset = when (session.uri) {
            "/" -> "index.html" to "text/html"
            "/editor.js" -> "editor.js" to "application/javascript"
            "/config.js" -> "config.js" to "application/javascript"
            "/videos.js" -> "videos.js" to "application/javascript"
            "/settings-archive.js" -> "settings-archive.js" to "application/javascript"
            "/editor.css" -> "editor.css" to "text/css"
            else -> null
        }
        if (asset != null && session.method == Method.GET) {
            return reply(Response.Status.OK, context.assets.open("dashboard-editor/${asset.first}").bufferedReader().use { it.readText() }, asset.second)
        }
        if (session.uri == "/api/logs" && session.method == Method.GET) {
            val logs = AppLog.openDownload()
            val response = if (logs == null) {
                newFixedLengthResponse(Response.Status.OK, "text/plain; charset=utf-8", "No retained HAL logs.\n")
            } else {
                newChunkedResponse(Response.Status.OK, "text/plain; charset=utf-8", logs)
            }
            return response.editorHeaders().apply {
                addHeader("Content-Disposition", "attachment; filename=\"hal-logs.txt\"")
            }
        }
        if (session.uri == "/api/artwork" && session.method == Method.GET) {
            return reply(Response.Status.OK, localArtwork.listing().toString())
        }
        if (session.uri == "/api/artwork/file" && session.method == Method.GET) {
            val id = session.parameters["id"]?.singleOrNull().orEmpty()
            val bytes = localArtwork.read(id) ?: return error(Response.Status.NOT_FOUND, "That uploaded image is no longer available.")
            return newFixedLengthResponse(Response.Status.OK, "application/octet-stream", bytes.inputStream(), bytes.size.toLong()).editorHeaders()
        }
        if (session.uri in listOf("/api/artwork/upload", "/api/artwork/delete") && session.method == Method.POST) {
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            val upload = session.uri.endsWith("/upload")
            val maxLength = if (upload) MAX_LOCAL_ARTWORK_BYTES else 200
            if (headers["origin"] != url || headers["content-type"] != "application/octet-stream" ||
                headers.containsKey("transfer-encoding") || length !in 1..maxLength
            ) return error(Response.Status.BAD_REQUEST, "Invalid artwork request.")
            return try {
                val bytes = ByteArray(length)
                DataInputStream(session.inputStream).readFully(bytes)
                check(!closed) { "Editor session ended." }
                val uploaded = if (upload) {
                    localArtwork.upload(bytes, headers["x-artwork-name"].orEmpty(), headers["x-artwork-id"])
                } else if (!localArtwork.delete(bytes.decodeToString())) {
                    return error(Response.Status.NOT_FOUND, "That image has already been removed.")
                } else null
                reply(Response.Status.OK, localArtwork.listing().put("uploadedId", uploaded?.id).put("created", uploaded?.created).toString())
            } catch (e: IllegalArgumentException) {
                error(Response.Status.BAD_REQUEST, e.message ?: "Invalid artwork.")
            } catch (_: IOException) {
                error(Response.Status.INTERNAL_ERROR, "HAL could not update the artwork library.")
            }
        }
        val read = session.method == Method.GET && session.uri in listOf("/api/state", "/api/catalog", "/api/settings/options", "/api/videos", "/api/config")
        val write = session.method == Method.POST && session.uri in listOf("/api/apply", "/api/restore",
            "/api/settings/export", "/api/settings/preview", "/api/settings/import", "/api/videos", "/api/config", "/api/card/preview")
        if (!read && !write) return error(Response.Status.NOT_FOUND, "Page not found.")
        val settingsRequest = session.uri.startsWith("/api/settings/")

        val body = if (write) {
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            if (settingsRequest && length > EditorMaxBytes) {
                return error(Response.Status.PAYLOAD_TOO_LARGE, "The settings request exceeds 4 MiB.")
            }
            if (headers["origin"] != url || headers["content-type"]?.substringBefore(';') != "application/json" ||
                headers.containsKey("transfer-encoding") ||
                length !in 1..EditorMaxBytes
            ) return error(Response.Status.BAD_REQUEST, "Invalid editor request.")
            try {
                // JSON requests use UTF-8 even without a charset parameter.
                val bytes = ByteArray(length)
                DataInputStream(session.inputStream).readFully(bytes)
                JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
            } catch (_: Exception) {
                return error(Response.Status.BAD_REQUEST, if (settingsRequest) "Invalid settings data." else "Invalid dashboard data.")
            }
        } else null
        return try {
            val result = runBlocking {
                withTimeoutOrNull(if (session.uri == "/api/config") 45_000 else 5000) {
                    withContext(Dispatchers.Main) { if (closed) null else api(session.uri, body) }
                }
            }
            if (result == null) error(Response.Status.CONFLICT, "HAL could not confirm the request. Reload the editor to check the saved settings.")
            else reply(Response.Status.OK, result.toString())
        } catch (e: Exception) {
            val message = if (session.uri == "/api/config")
                (e as? IllegalArgumentException)?.message ?: "The integration could not be connected or the settings could not be confirmed. Check the connection and login, then reload this section."
                else if (session.uri == "/api/videos")
                (e as? IllegalArgumentException)?.message ?: "The video library could not be saved. Check the links and reload if another editor changed it."
                else if (session.uri == "/api/card/preview")
                (e as? IllegalArgumentException)?.message ?: "Paste valid HAL card JSON copied from Card settings."
                else if (settingsRequest) "Check that the file contains valid HAL settings and that the selection is current."
                else "The dashboard could not be saved. Check the card positions and sizes."
            error(Response.Status.BAD_REQUEST, message)
        }
    }
}

internal fun editorAddress(context: Context): LinkAddress? {
    val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return null
    return connectivity.allNetworks.asSequence().filter { network ->
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return@filter false
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }.flatMap { connectivity.getLinkProperties(it)?.linkAddresses.orEmpty().asSequence() }
        .firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress && !it.address.isLinkLocalAddress }
}

@Composable
internal fun DashboardEditorInfo(url: String, onDismiss: () -> Unit) {
    TopDialog(
        title = "Dashboard editor",
        onDismiss = onDismiss,
        buttons = listOf(DialogButton("Close", primary = true, onClick = onDismiss)),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Open this address on a device on the same network.")
            Text(url)
            Text("The editor stays available while another app is playing.")
            Text("Use Settings → Enable Web Editor to turn it off.")
            val qr = remember(url) { QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 49, 49) }
            Canvas(Modifier.size(160.dp)) {
                drawRect(Color.White)
                val cell = (size.minDimension / qr.width).toInt().toFloat().coerceAtLeast(1f)
                val offset = (size.minDimension - qr.width * cell) / 2
                for (y in 0 until qr.height) for (x in 0 until qr.width) {
                    if (qr[x, y]) drawRect(Color.Black, Offset(offset + x * cell, offset + y * cell), Size(cell, cell))
                }
            }
        }
    }
}
