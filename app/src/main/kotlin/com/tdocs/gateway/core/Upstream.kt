package com.tdocs.gateway.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder

data class HttpResponse(
    val status: Int,
    val contentType: String,
    val body: ByteArray,
    val headers: Map<String, String>,
)

class RawStream(
    val connection: HttpURLConnection,
    val status: Int,
    val contentType: String,
    val headers: Map<String, String>,
    val input: InputStream?,
    val errorBody: ByteArray?,
) {
    fun close() {
        try {
            input?.close()
        } catch (_: Exception) {
        }
        try {
            connection.disconnect()
        } catch (_: Exception) {
        }
    }
}

object Upstream {
    init {
        // 仅设置当前 App 的 Java HTTP 默认值；不引入第三方网络运行时。
        if (System.getProperty("http.keepAlive") == null) System.setProperty("http.keepAlive", "true")
        if (System.getProperty("http.maxConnections") == null) System.setProperty("http.maxConnections", "16")
    }

    private fun urlWithXsrf(path: String, tok: String): URL {
        val separator = if (path.contains('?')) "&" else "?"
        return URL(path + separator + "xsrf=" + URLEncoder.encode(tok, "UTF-8"))
    }

    private fun baseHeaders(credential: Credential, tok: String, accept: String): Map<String, String> = mapOf(
        "accept" to accept,
        "accept-encoding" to "identity",
        "origin" to Tdocs.BASE_URL,
        "referer" to "${Tdocs.BASE_URL}/",
        "user-agent" to Tdocs.USER_AGENT,
        "cookie" to buildCookieHeader(credential.cookie, tok),
    )

    private fun open(
        method: String,
        path: String,
        body: J?,
        credential: Credential,
        accept: String,
        readTimeoutMs: Int,
    ): HttpURLConnection {
        val tok = xsrfOfCredential(credential)
        val connection = urlWithXsrf(path, tok).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.instanceFollowRedirects = false
        connection.connectTimeout = Tdocs.CONNECT_TIMEOUT_MS
        connection.readTimeout = readTimeoutMs
        // 不再强制 Connection: close。HttpURLConnection 在完整读取响应后可复用 TCP/TLS 连接，
        // 避免每次对话都重新进行 DNS、握手和慢启动。
        for ((name, value) in baseHeaders(credential, tok, accept)) {
            connection.setRequestProperty(name, value)
        }
        if (body != null) {
            val payload = if (body is J.Obj) {
                val copy = J.Obj(LinkedHashMap(body.fields))
                copy.fields["xsrf"] = J.Str(tok)
                copy
            } else {
                body
            }
            val bytes = payload.toJson().toByteArray(Charsets.UTF_8)
            connection.doOutput = true
            connection.setRequestProperty("content-type", "application/json")
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
        }
        return connection
    }

    private fun headersOf(connection: HttpURLConnection): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for ((rawName, values) in connection.headerFields) {
            if (rawName == null || values == null || values.isEmpty()) continue
            map[rawName.lowercase()] = values.joinToString(", ")
        }
        return map
    }

    private fun readAll(input: InputStream?): ByteArray {
        if (input == null) return ByteArray(0)
        return input.use { stream ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
            }
            out.toByteArray()
        }
    }

    fun postJson(
        path: String,
        body: J,
        credential: Credential,
        accept: String = "application/json, text/plain",
        readTimeoutMs: Int = 20_000,
    ): HttpResponse {
        val connection = try {
            open("POST", path, body, credential, accept, readTimeoutMs)
        } catch (error: IOException) {
            throw wrapNetworkError(error)
        }
        try {
            val status = connection.responseCode
            val contentType = connection.contentType.orEmpty()
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val bytes = readAll(stream)
            return HttpResponse(status, contentType, bytes, headersOf(connection))
        } catch (error: SocketTimeoutException) {
            throw UpstreamException("本地策略：上游 ${readTimeoutMs / 1000} 秒没有数据", status = 504)
        } catch (error: IOException) {
            throw wrapNetworkError(error)
        } finally {
            connection.disconnect()
        }
    }

    fun getJson(
        path: String,
        credential: Credential,
        accept: String = "application/json, text/plain",
        readTimeoutMs: Int = 20_000,
    ): HttpResponse {
        val connection = try {
            open("GET", path, null, credential, accept, readTimeoutMs)
        } catch (error: IOException) {
            throw wrapNetworkError(error)
        }
        try {
            val status = connection.responseCode
            val contentType = connection.contentType.orEmpty()
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            return HttpResponse(status, contentType, readAll(stream), headersOf(connection))
        } catch (error: SocketTimeoutException) {
            throw UpstreamException("本地策略：上游 ${readTimeoutMs / 1000} 秒没有数据", status = 504)
        } catch (error: IOException) {
            throw wrapNetworkError(error)
        } finally {
            connection.disconnect()
        }
    }

    fun openSse(
        path: String,
        body: J,
        credential: Credential,
        readTimeoutMs: Int = Tdocs.IDLE_TIMEOUT_MS,
    ): RawStream {
        val connection = try {
            open("POST", path, body, credential, "text/event-stream", readTimeoutMs)
        } catch (error: IOException) {
            throw wrapNetworkError(error)
        }
        try {
            val status = connection.responseCode
            val contentType = connection.contentType.orEmpty()
            val headers = headersOf(connection)
            if (status !in 200..299) {
                return RawStream(connection, status, contentType, headers, null, readAll(connection.errorStream))
            }
            val stream = try {
                connection.inputStream
            } catch (error: IOException) {
                return RawStream(connection, status, contentType, headers, null, readAll(connection.errorStream))
            }
            return RawStream(connection, status, contentType, headers, stream, null)
        } catch (error: SocketTimeoutException) {
            connection.disconnect()
            throw UpstreamException("本地策略：上游 ${readTimeoutMs / 1000} 秒没有数据", status = 504)
        } catch (error: IOException) {
            connection.disconnect()
            throw wrapNetworkError(error)
        }
    }

    fun uploadImage(bytes: ByteArray, mimeType: String, credential: Credential): String {
        val mime = mimeType.trim().lowercase().ifEmpty { IMAGE_MIME_DEFAULT }
        val extension = when (mime) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/bmp" -> "bmp"
            "image/svg+xml" -> "svg"
            else -> "png"
        }
        val boundary = "----DocsGateway${randomHex(8)}"
        val out = ByteArrayOutputStream()
        out.write("--$boundary\r\n".toByteArray())
        out.write("Content-Disposition: form-data; name=\"file\"; filename=\"image.$extension\"\r\n".toByteArray())
        out.write("Content-Type: $mime\r\n\r\n".toByteArray())
        out.write(bytes)
        out.write("\r\n--$boundary--\r\n".toByteArray())

        val tok = xsrfOfCredential(credential)
        val connection = (URL("${Tdocs.IMAGE_UPLOAD_PATH}?usage=5&xsrf=${URLEncoder.encode(tok, "UTF-8")}").openConnection() as HttpURLConnection)
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = Tdocs.CONNECT_TIMEOUT_MS
            connection.readTimeout = 30_000
            connection.doOutput = true
            for ((name, value) in baseHeaders(credential, tok, "application/json")) {
                connection.setRequestProperty(name, value)
            }
            connection.setRequestProperty("content-type", "multipart/form-data; boundary=$boundary")
            connection.setFixedLengthStreamingMode(out.size())
            connection.outputStream.use { it.write(out.toByteArray()) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val payload = JsonParser.parseOrNull(String(readAll(stream), Charsets.UTF_8))
            if (status !in 200..299) {
                throw UpstreamException(
                    "${Tdocs.PROVIDER_NAME} 返回 HTTP $status：${(payload?.toJson() ?: "").take(300)}",
                    status = status,
                )
            }
            val business = businessErrorOf(payload)
            if (business != null) throw UpstreamException(business.message, business.status, business.retcode, business.signIn)
            val url = payload.field("url").asStringOrNull()
                ?: payload.field("result")?.field("url").asStringOrNull()
            if (url.isNullOrBlank()) throw UpstreamException("上游上传图片没有返回 url（本地策略）", status = 502)
            return url
        } catch (error: SocketTimeoutException) {
            throw UpstreamException("本地策略：图片上传 30 秒没有数据", status = 504)
        } catch (error: IOException) {
            throw wrapNetworkError(error)
        } finally {
            connection.disconnect()
        }
    }

    fun cancel(credential: Credential, threadId: String): Boolean {
        val id = threadId.trim()
        if (id.isEmpty()) return false
        return try {
            val response = postJson(Tdocs.CANCEL_PATH, jobj("thread_id" to jstr(id)), credential)
            val payload = JsonParser.parseOrNull(String(response.body, Charsets.UTF_8))
            retcodeOf(payload) == 0
        } catch (_: Exception) {
            false
        }
    }

    fun userInfo(credential: Credential, readTimeoutMs: Int = 20_000): J {
        val response = getJson(
            "${Tdocs.USER_INFO_PATH}?get_vip_info=1",
            credential,
            readTimeoutMs = readTimeoutMs,
        )
        return checkJson(response)
    }

    fun checkJson(response: HttpResponse): J {
        val text = String(response.body, Charsets.UTF_8)
        val payload = if (text.isBlank()) null else JsonParser.parseOrNull(text)
        if (response.status !in 200..299) {
            val snippet = text.trim().take(300)
            val message = if (snippet.isNotEmpty()) {
                "${Tdocs.PROVIDER_NAME} 返回 HTTP ${response.status}：$snippet"
            } else {
                "${Tdocs.PROVIDER_NAME} 返回 HTTP ${response.status}"
            }
            throw UpstreamException(message, response.status, null, if (response.status == 401) "kept" else "")
        }
        val business = businessErrorOf(payload)
        if (business != null) {
            throw UpstreamException(business.message, business.status, business.retcode, business.signIn)
        }
        if (payload == null) throw UpstreamException("上游返回的不是 JSON（本地策略）", status = 502)
        return payload
    }

    private fun wrapNetworkError(error: IOException): UpstreamException {
        if (error is SocketTimeoutException) {
            return UpstreamException("本地策略：上游连接超时", status = 504)
        }
        return UpstreamException(
            "连接 ${Tdocs.PROVIDER_NAME} 失败：${error.message ?: error.javaClass.simpleName}",
            status = 502,
        )
    }
}
