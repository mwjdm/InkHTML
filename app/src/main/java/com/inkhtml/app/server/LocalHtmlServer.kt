package com.inkhtml.app.server

import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class LocalHtmlServer(private val libraryRootDir: File) {

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var executor: ExecutorService? = null

    @Volatile
    private var running = false

    val port: Int
        get() = serverSocket?.localPort ?: -1

    @Synchronized
    fun start() {
        if (running && serverSocket != null) return
        libraryRootDir.mkdirs()
        val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        serverSocket = socket
        executor = Executors.newCachedThreadPool { r ->
            Thread(r, "InkHtmlHttpWorker").apply { isDaemon = true }
        }
        running = true
        acceptThread = Thread({
            while (running) {
                try {
                    val client = socket.accept()
                    executor?.execute { handleClient(client) }
                } catch (_: Exception) {
                    if (!running) break
                }
            }
        }, "InkHtmlHttpAccept").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        executor?.shutdownNow()
        executor = null
    }

    fun buildDocumentUrl(docId: String, entryFile: String): String {
        start()
        val cleanEntry = entryFile.trimStart('/')
        return "http://127.0.0.1:$port/doc/$docId/$cleanEntry"
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 10_000
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            // Drain headers
            while (true) {
                val header = reader.readLine() ?: break
                if (header.isEmpty()) break
            }

            val parts = requestLine.split(" ")
            if (parts.size < 2) {
                sendError(s.getOutputStream(), 400, "Bad Request")
                return
            }

            val rawTarget = parts[1].substringBefore('?').substringBefore('#')
            val decodedPath = runCatching {
                URLDecoder.decode(rawTarget, Charsets.UTF_8.name())
            }.getOrElse { rawTarget }

            if (!decodedPath.startsWith("/doc/")) {
                sendError(s.getOutputStream(), 404, "Not Found")
                return
            }

            val subPath = decodedPath.removePrefix("/doc/")
            val docId = subPath.substringBefore('/')
            if (docId.isEmpty() || docId.contains("..")) {
                sendError(s.getOutputStream(), 403, "Forbidden")
                return
            }

            val docRoot = File(libraryRootDir, docId)
            val canonicalRoot = runCatching { docRoot.canonicalFile }.getOrNull()
            if (canonicalRoot == null || !canonicalRoot.exists()) {
                sendError(s.getOutputStream(), 404, "Document Not Found")
                return
            }

            val relFile = if (subPath.contains('/')) subPath.substringAfter('/') else ""
            var targetFile = if (relFile.isEmpty()) File(canonicalRoot, "index.html") else File(canonicalRoot, relFile)
            if (targetFile.isDirectory) {
                targetFile = File(targetFile, "index.html")
            }

            val canonicalTarget = runCatching { targetFile.canonicalFile }.getOrNull()
            if (canonicalTarget == null ||
                (!canonicalTarget.path.startsWith(canonicalRoot.path + File.separator) && canonicalTarget != canonicalRoot)
            ) {
                sendError(s.getOutputStream(), 403, "Forbidden")
                return
            }

            if (!canonicalTarget.exists() || !canonicalTarget.isFile) {
                sendError(s.getOutputStream(), 404, "File Not Found")
                return
            }

            val mimeType = detectMimeType(canonicalTarget.name)
            val length = canonicalTarget.length()
            val out = s.getOutputStream()
            val headerBytes = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: $mimeType\r\n")
                append("Content-Length: $length\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Cache-Control: no-cache\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray(Charsets.US_ASCII)

            out.write(headerBytes)
            BufferedInputStream(canonicalTarget.inputStream()).use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                }
            }
            out.flush()
        }
    }

    private fun sendError(out: OutputStream, code: Int, message: String) {
        val body = "$code $message".toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $code $message\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.US_ASCII)
        out.write(headers)
        out.write(body)
        out.flush()
    }

    companion object {
        fun detectMimeType(fileName: String): String {
            return when (fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
                "html", "htm" -> "text/html; charset=utf-8"
                "js", "mjs" -> "application/javascript; charset=utf-8"
                "css" -> "text/css; charset=utf-8"
                "json" -> "application/json; charset=utf-8"
                "svg" -> "image/svg+xml"
                "png" -> "image/png"
                "jpg", "jpeg" -> "image/jpeg"
                "gif" -> "image/gif"
                "webp" -> "image/webp"
                "ico" -> "image/x-icon"
                "woff" -> "font/woff"
                "woff2" -> "font/woff2"
                "ttf" -> "font/ttf"
                "otf" -> "font/otf"
                "wasm" -> "application/wasm"
                "mp4" -> "video/mp4"
                "mp3" -> "audio/mpeg"
                "pdf" -> "application/pdf"
                "xml" -> "application/xml; charset=utf-8"
                "txt" -> "text/plain; charset=utf-8"
                else -> "application/octet-stream"
            }
        }
    }
}
