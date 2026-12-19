package com.tdocs.gateway.http

import com.tdocs.gateway.core.Outcome
import com.tdocs.gateway.core.ResponseSink
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class HttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: ByteArray,
)

class HttpServer(
    private val port: Int,
    private val bindAll: Boolean,
    private val router: (HttpRequest) -> Outcome,
) {
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    @Volatile
    private var running = false

    private val threadCounter = AtomicInteger()
    private val pool = ThreadPoolExecutor(
        2,
        96,
        60,
        TimeUnit.SECONDS,
        SynchronousQueue(),
    ) { runnable ->
        Thread(runnable, "docs-gateway-http-${threadCounter.incrementAndGet()}").apply { isDaemon = true }
    }

    val boundPort: Int
        get() = serverSocket?.localPort ?: port

    fun start() {
        if (running) return
        val socket = ServerSocket()
        socket.reuseAddress = true
        val address = InetSocketAddress(
            if (bindAll) InetAddress.getByName("0.0.0.0") else InetAddress.getByName("127.0.0.1"),
            port,
        )
        socket.bind(address, 50)
        serverSocket = socket
        running = true
        acceptThread = Thread({
            while (running) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    if (!running) break
                    continue
                }
                try {
                    pool.execute { handle(client) }
                } catch (_: RejectedExecutionException) {
                    try {
                        client.close()
                    } catch (_: Exception) {
                    }
                }
            }
        }, "docs-gateway-accept").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null
        pool.shutdownNow()
    }

    private fun handle(socket: Socket) {
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 30_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream(), 16 * 1024)

            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 3) {
                writeJson(output, 400, "请求行无效（本地策略）")
                return
            }
            val method = parts[0].uppercase()
            val target = parts[1]
            val path = target.substringBefore('?')
            val query = parseQuery(target.substringAfter('?', ""))

            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val cut = line.indexOf(':')
                if (cut <= 0) continue
                headers[line.substring(0, cut).trim().lowercase()] = line.substring(cut + 1).trim()
            }

            if (headers["expect"]?.contains("100-continue", ignoreCase = true) == true) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray())
                output.flush()
            }

            val body = try {
                readBody(input, headers)
            } catch (error: BodyTooLarge) {
                writeJson(output, 413, "请求体超过 12 MiB 上限（本地策略）")
                return
            }

            val request = HttpRequest(method, path, query, headers, body)
            val outcome = try {
                router(request)
            } catch (error: Exception) {
                Outcome(
                    status = 500,
                    contentType = "application/json; charset=utf-8",
                    body = com.tdocs.gateway.core.openAiErrorBody(
                        "网关内部错误：${error.message ?: error.javaClass.simpleName}",
                        500,
                    ).toByteArray(Charsets.UTF_8),
                )
            }
            writeOutcome(output, outcome)
        } catch (_: IOException) {
        } catch (_: Exception) {
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private class BodyTooLarge : Exception()

    private fun readBody(input: InputStream, headers: Map<String, String>): ByteArray {
        val transferEncoding = headers["transfer-encoding"]?.lowercase().orEmpty()
        if (transferEncoding.contains("chunked")) {
            return readChunked(input)
        }
        val length = headers["content-length"]?.toLongOrNull() ?: 0L
        if (length <= 0) return ByteArray(0)
        if (length > MAX_BODY) throw BodyTooLarge()
        val bytes = ByteArray(length.toInt())
        var offset = 0
        while (offset < bytes.size) {
            val read = input.read(bytes, offset, bytes.size - offset)
            if (read < 0) throw IOException("请求体未读完")
            offset += read
        }
        return bytes
    }

    private val chunkBuffer = ByteArray(8 * 1024)

    private fun readChunked(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLine(input) ?: throw IOException("chunked 请求体缺少长度")
            val size = sizeLine.substringBefore(';').trim().toLongOrNull(16) ?: throw IOException("chunked 长度非法")
            if (size == 0L) {
                while (true) {
                    val trailer = readLine(input) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            if (out.size().toLong() + size > MAX_BODY) throw BodyTooLarge()
            var remaining = size
            while (remaining > 0) {
                val step = minOf(remaining, chunkBuffer.size.toLong()).toInt()
                val read = input.read(chunkBuffer, 0, step)
                if (read < 0) throw IOException("chunked 请求体未读完")
                out.write(chunkBuffer, 0, read)
                remaining -= read
            }
            readLine(input)
        }
        return out.toByteArray()
    }

    private fun writeJson(output: OutputStream, status: Int, message: String) {
        val body = com.tdocs.gateway.core.openAiErrorBody(message, status).toByteArray(Charsets.UTF_8)
        val outcome = Outcome(status, "application/json; charset=utf-8", emptyMap(), body)
        writeOutcome(output, outcome)
    }

    private fun writeOutcome(output: OutputStream, outcome: Outcome) {
        val head = StringBuilder(256)
        head.append("HTTP/1.1 ").append(outcome.status).append(' ').append(statusText(outcome.status)).append("\r\n")
        head.append("Content-Type: ").append(outcome.contentType).append("\r\n")
        head.append("Access-Control-Allow-Origin: *\r\n")
        head.append("Access-Control-Allow-Headers: Authorization, Content-Type, x-api-key, x-goog-api-key, ")
            .append("x-tdocs-session, x-session-id, x-conversation-id, x-new-conversation, x-tdocs-account\r\n")
        head.append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
        head.append("Connection: close\r\n")
        for ((name, value) in outcome.headers) {
            head.append(name).append(": ").append(value).append("\r\n")
        }
        val streamer = outcome.streamer
        if (streamer != null) {
            head.append("Transfer-Encoding: chunked\r\n\r\n")
            var started = false
            try {
                output.write(head.toString().toByteArray(Charsets.UTF_8))
                output.flush()
                started = true
                streamer(ChunkedSink(output))
            } catch (_: IOException) {
            } finally {
                if (!started) {
                    // 响应头都没发出去，streamer 不会被调用：通知引擎释放上游连接。
                    try {
                        outcome.onDrop?.invoke()
                    } catch (_: Exception) {
                    }
                } else {
                    try {
                        output.write("0\r\n\r\n".toByteArray())
                        output.flush()
                    } catch (_: IOException) {
                    }
                }
            }
        } else {
            val body = outcome.body ?: ByteArray(0)
            head.append("Content-Length: ").append(body.size).append("\r\n\r\n")
            output.write(head.toString().toByteArray(Charsets.UTF_8))
            output.write(body)
            output.flush()
        }
    }

    private class ChunkedSink(private val output: OutputStream) : ResponseSink {
        override fun write(text: String): Int {
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.isEmpty()) return 0
            output.write(Integer.toHexString(bytes.size).toByteArray())
            output.write("\r\n".toByteArray())
            output.write(bytes)
            output.write("\r\n".toByteArray())
            output.flush()
            return bytes.size
        }
    }

    private fun parseQuery(raw: String): Map<String, String> {
        if (raw.isEmpty()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (pair in raw.split('&')) {
            if (pair.isEmpty()) continue
            val key = decodeUrl(pair.substringBefore('='))
            val value = decodeUrl(pair.substringAfter('=', ""))
            if (key.isNotEmpty()) map.putIfAbsent(key, value)
        }
        return map
    }

    private fun decodeUrl(value: String): String = try {
        java.net.URLDecoder.decode(value, "UTF-8")
    } catch (_: Exception) {
        value
    }

    private fun readLine(input: InputStream): String? {
        val buffer = StringBuilder()
        while (true) {
            val read = input.read()
            if (read < 0) return if (buffer.isEmpty()) null else buffer.toString()
            when (read.toChar()) {
                '\n' -> return buffer.toString()
                '\r' -> Unit
                else -> {
                    if (buffer.length < 8192) buffer.append(read.toChar())
                }
            }
        }
    }

    private fun statusText(status: Int): String = when (status) {
        200 -> "OK"
        204 -> "No Content"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        413 -> "Payload Too Large"
        429 -> "Too Many Requests"
        500 -> "Internal Server Error"
        502 -> "Bad Gateway"
        503 -> "Service Unavailable"
        504 -> "Gateway Timeout"
        else -> "Unknown"
    }

    companion object {
        private const val MAX_BODY = 12L * 1024 * 1024
    }
}
