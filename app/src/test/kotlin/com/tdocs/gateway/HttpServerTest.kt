package com.tdocs.gateway

import com.tdocs.gateway.core.Outcome
import com.tdocs.gateway.http.HttpRequest
import com.tdocs.gateway.http.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class HttpServerTest {
    @Test
    fun streamsChunkedSse() {
        val server = HttpServer(0, false) {
            Outcome(
                status = 200,
                contentType = "text/event-stream; charset=utf-8",
                streamer = { sink ->
                    sink.write("data: {\"n\":1}\n\n")
                    sink.write("data: [DONE]\n\n")
                },
            )
        }
        server.start()
        try {
            val connection = URL("http://127.0.0.1:${server.boundPort}/v1/chat/completions").openConnection() as HttpURLConnection
            connection.setRequestProperty("Accept", "text/event-stream")
            assertEquals(200, connection.responseCode)
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            assertTrue(body.contains("data: {\"n\":1}"))
            assertTrue(body.contains("[DONE]"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun readsPostBodyAndAuthHeader() {
        var captured: HttpRequest? = null
        val server = HttpServer(0, false) { request ->
            captured = request
            Outcome(200, "application/json", body = "{\"ok\":true}".toByteArray())
        }
        server.start()
        try {
            val connection = URL("http://127.0.0.1:${server.boundPort}/v1/chat/completions?x=1").openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Authorization", "Bearer sk-test")
            connection.outputStream.use { it.write("{\"model\":\"hy4-flash-free\"}".toByteArray()) }
            assertEquals(200, connection.responseCode)
            val body = connection.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
            assertTrue(body.contains("true"))
            val request = captured
            assertEquals("POST", request?.method)
            assertEquals("/v1/chat/completions", request?.path)
            assertEquals("1", request?.query?.get("x"))
            assertEquals("Bearer sk-test", request?.headers?.get("authorization"))
            assertTrue(request?.body?.toString(Charsets.UTF_8)?.contains("hy4-flash-free") == true)
        } finally {
            server.stop()
        }
    }
}
