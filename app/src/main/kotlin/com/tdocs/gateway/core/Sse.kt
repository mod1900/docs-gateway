package com.tdocs.gateway.core

data class SseFrame(val data: String, val event: String, val id: String)

/**
 * 增量 SSE 解析器。对齐 magpie-tdocs createSseParser：支持 BOM、CRLF/CR/LF、跨块 CRLF、注释行、
 * 多行 data 拼接；event/id 只记录不参与分派。
 */
class SseParser {
    private val buffer = StringBuilder()
    private var pendingCarriageReturn = false
    private var started = false
    private val dataLines = ArrayList<String>()
    private var eventName = ""
    private var eventId = ""

    private fun drain(): List<SseFrame> {
        if (dataLines.isEmpty()) {
            eventName = ""
            eventId = ""
            return emptyList()
        }
        val frame = SseFrame(dataLines.joinToString("\n"), eventName, eventId)
        dataLines.clear()
        eventName = ""
        eventId = ""
        return listOf(frame)
    }

    private fun processLine(line: String): List<SseFrame> {
        if (line.isEmpty()) return drain()
        if (line.startsWith(":")) return emptyList()
        val separator = line.indexOf(':')
        val field = if (separator < 0) line else line.substring(0, separator)
        var value = if (separator < 0) "" else line.substring(separator + 1)
        if (value.startsWith(" ")) value = value.substring(1)
        when (field) {
            "data" -> dataLines.add(value)
            "event" -> eventName = value
            "id" -> eventId = value
        }
        return emptyList()
    }

    fun push(text: String): List<SseFrame> {
        var chunk = text
        if (!started) {
            started = true
            if (chunk.startsWith("\uFEFF")) chunk = chunk.substring(1)
        }
        if (pendingCarriageReturn && chunk.startsWith("\n")) chunk = chunk.substring(1)
        pendingCarriageReturn = chunk.endsWith("\r")
        if (chunk.indexOf('\r') >= 0) {
            chunk = chunk.replace("\r\n", "\n").replace('\r', '\n')
        }
        buffer.append(chunk)
        val frames = ArrayList<SseFrame>()
        var newlineIndex = buffer.indexOf("\n")
        while (newlineIndex >= 0) {
            val line = buffer.substring(0, newlineIndex)
            buffer.delete(0, newlineIndex + 1)
            frames.addAll(processLine(line))
            newlineIndex = buffer.indexOf("\n")
        }
        return frames
    }

    fun end(): List<SseFrame> {
        val frames = ArrayList<SseFrame>()
        if (buffer.isNotEmpty()) {
            frames.addAll(processLine(buffer.toString()))
            buffer.setLength(0)
        }
        frames.addAll(drain())
        return frames
    }
}

sealed class UpstreamFrame {
    data class Payload(val payload: J) : UpstreamFrame()
    data class Business(val error: BusinessError) : UpstreamFrame()
    object End : UpstreamFrame()
}

/**
 * 把上游 SSE 字节流按事件逐步吐出。调用方每次 next() 拿到一帧 payload / 业务错误 / 结束。
 */
class UpstreamTurnReader(private val reader: java.io.Reader, firstText: String) {
    private val parser = SseParser()
    private val queue = java.util.ArrayDeque<UpstreamFrame>()
    private var pendingText = firstText
    private var finished = false
    private val charBuffer = CharArray(8192)

    private fun enqueue(frames: List<SseFrame>) {
        for (frame in frames) {
            val raw = frame.data.trim()
            if (raw.isEmpty()) continue
            val payload = JsonParser.parseOrNull(raw) ?: continue
            if (payload is J.Obj && payload.field("type") is J.Str) {
                queue.add(UpstreamFrame.Payload(payload))
                continue
            }
            val business = businessErrorOf(payload)
            if (business != null) queue.add(UpstreamFrame.Business(business))
        }
    }

    private fun fill() {
        while (queue.isEmpty() && !finished) {
            if (pendingText.isNotEmpty()) {
                val text = pendingText
                pendingText = ""
                enqueue(parser.push(text))
                continue
            }
            val read = reader.read(charBuffer)
            if (read < 0) {
                finished = true
                enqueue(parser.end())
                break
            }
            if (read > 0) enqueue(parser.push(String(charBuffer, 0, read)))
        }
    }

    fun next(): UpstreamFrame {
        fill()
        return if (queue.isEmpty()) UpstreamFrame.End else queue.removeFirst()
    }

    fun close() {
        try {
            reader.close()
        } catch (_: Exception) {
        }
    }
}

class EventState(
    private val collectContent: Boolean = true,
    private val onText: ((String) -> Unit)? = null,
    private val onReasoning: ((String) -> Unit)? = null,
    private val onThread: ((String) -> Unit)? = null,
    private val onUsage: ((Usage) -> Unit)? = null,
    private val onCredits: ((J?) -> Unit)? = null,
) {
    data class Usage(
        val inputTokens: Int,
        val outputTokens: Int,
        val modelId: String,
        val cachedTokens: Int? = null,
    )

    var threadId: String = ""
        private set
    private val textBuffer = StringBuilder()
    private val reasoningBuffer = StringBuilder()
    val text: String
        get() = textBuffer.toString()
    val reasoning: String
        get() = reasoningBuffer.toString()
    var finished: Boolean = false
        private set
    var error: BusinessError? = null
    var usage: Usage? = null
        private set

    fun apply(payload: J) {
        if (error != null) return
        val type = payload.str("type")
        when (type) {
            "RUN_STARTED" -> {
                val id = payload.str("threadId")
                if (id.isNotEmpty()) {
                    threadId = id
                    onThread?.invoke(id)
                }
            }
            "TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_CHUNK" -> {
                val delta = payload.str("delta")
                if (delta.isNotEmpty()) {
                    if (collectContent) textBuffer.append(delta)
                    onText?.invoke(delta)
                }
            }
            "REASONING_MESSAGE_CONTENT", "REASONING_MESSAGE_CHUNK" -> {
                val delta = payload.str("delta")
                if (delta.isNotEmpty()) {
                    if (collectContent) reasoningBuffer.append(delta)
                    onReasoning?.invoke(delta)
                }
            }
            "TOOL_CALL_START", "TOOL_CALL_ARGS", "TOOL_CALL_END", "TOOL_CALL_CHUNK", "TOOL_CALL_RESULT" -> Unit
            "RUN_FINISHED" -> finished = true
            "RUN_ERROR" -> error = runErrorOf(payload)
            "CUSTOM" -> {
                val name = payload.str("name")
                if (name == "USAGE_UPDATE") {
                    val value = payload.field("value") as? J.Obj
                    if (value != null) {
                        val usageValue = Usage(
                            inputTokens = value.int("input_tokens"),
                            outputTokens = value.int("output_tokens"),
                            modelId = value.str("model_id"),
                            cachedTokens = value.field("cached_read_tokens").asIntOrNull(),
                        )
                        usage = usageValue
                        onUsage?.invoke(usageValue)
                    }
                } else if (name == "CREDITS" || name == "CREDITS_UPDATE") {
                    onCredits?.invoke(payload.field("value"))
                }
            }
        }
    }
}

fun runErrorOf(payload: J): BusinessError {
    val rawRetcode = payload.long("retcode", Long.MIN_VALUE)
    val message = payload.str("message").trim()
    if (rawRetcode != Long.MIN_VALUE) {
        val business = businessErrorOf(
            jobj(
                "retcode" to jnum(rawRetcode),
                "msg" to jstr(message),
            ),
        )
        if (business != null) return business
    }
    return BusinessError(
        retcode = if (rawRetcode != Long.MIN_VALUE) rawRetcode.toInt() else null,
        status = 502,
        message = message.ifEmpty { "服务暂时不可用,请稍后重试" },
    )
}
