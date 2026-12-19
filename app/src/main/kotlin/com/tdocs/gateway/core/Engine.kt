package com.tdocs.gateway.core

import java.io.IOException
import java.io.InputStreamReader
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

interface ResponseSink {
    /** 写入一个完整 SSE chunk，并返回正文 UTF-8 字节数，避免调用方再次编码统计。 */
    fun write(text: String): Int
}

data class GatewayLog(
    val at: Long,
    val model: String,
    val status: Int,
    val durationMs: Long,
    val stream: Boolean,
    val promptTokens: Int,
    val completionTokens: Int,
    val preview: String,
    val error: String,
)

class GatewayStats {
    val total = AtomicLong()
    val success = AtomicLong()
    val failure = AtomicLong()
    val active = AtomicInteger()
    val bytesOut = AtomicLong()

    @Volatile
    var lastLatencyMs: Long = 0

    data class Snapshot(
        val total: Long,
        val success: Long,
        val failure: Long,
        val active: Int,
        val bytesOut: Long,
        val lastLatencyMs: Long,
    )

    fun snapshot(): Snapshot = Snapshot(total.get(), success.get(), failure.get(), active.get(), bytesOut.get(), lastLatencyMs)
}

class Outcome(
    val status: Int,
    val contentType: String,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    val streamer: ((ResponseSink) -> Unit)? = null,
    /** 连接在流式响应开始前就断开时调用，用来释放已占用的上游连接与统计计数。 */
    val onDrop: (() -> Unit)? = null,
)

class EngineConfig {
    @Volatile
    var idleTimeoutMs: Int = Tdocs.IDLE_TIMEOUT_MS

    /** 没有会话 ID 且只发一条消息时，延续该账号最近一次上游会话。 */
    @Volatile
    var continueSingleMessage: Boolean = true
}

internal data class ThreadResolution(
    val key: String,
    val anchor: String,
    val threadId: String,
    val reused: Boolean,
)

/**
 * 上游 thread_id 映射。
 * - 显式会话 ID：始终复用，哪怕客户端把历史裁短或改写。
 * - 携带历史：按首条用户消息匹配，不同对话互不串联。
 * - 单条新消息且没有会话 ID：延续该账号最近一次对话，避免每个消息都新建上游会话。
 */
internal class ConversationRegistry(private val maxEntries: Int = 500) {
    private data class Slot(val threadId: String, val anchor: String)

    private val slots = object : LinkedHashMap<String, Slot>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Slot>?): Boolean = size > maxEntries
    }
    private val generations = HashMap<String, Long>()

    private fun generationOf(base: String): Long = generations[base] ?: 0L

    private fun keyOf(base: String): String = base + "#" + generationOf(base)

    @Synchronized
    fun resolve(
        accountId: String,
        sessionId: String,
        anchor: String,
        hasHistory: Boolean,
        continueDefault: Boolean,
        forceNew: Boolean,
    ): ThreadResolution {
        val account = accountId.trim().ifEmpty { "anon" }
        val explicit = sessionId.trim()
        val base = if (explicit.isNotEmpty()) "$account::id:$explicit" else "$account::default"
        if (forceNew) {
            generations[base] = generationOf(base) + 1L
            val key = keyOf(base)
            slots.remove(key)
            return ThreadResolution(key, anchor, "", reused = false)
        }
        if (explicit.isNotEmpty()) {
            val key = keyOf(base)
            val slot = slots[key]
            return ThreadResolution(key, anchor, slot?.threadId.orEmpty(), reused = slot != null)
        }
        if (hasHistory) {
            val key = "$account::auto:${anchor.take(16)}"
            val slot = slots[key]
            val usable = slot != null && slot.anchor == anchor
            if (slot != null && !usable) slots.remove(key)
            return ThreadResolution(key, anchor, if (usable) slot!!.threadId else "", reused = usable)
        }
        if (continueDefault) {
            val key = keyOf(base)
            slots[key]?.let { return ThreadResolution(key, anchor, it.threadId, reused = true) }
            val recent = slots.entries.lastOrNull { it.key.startsWith("$account::auto:") }
            if (recent != null) {
                slots[key] = Slot(recent.value.threadId, anchor)
                return ThreadResolution(key, anchor, recent.value.threadId, reused = true)
            }
            return ThreadResolution(key, anchor, "", reused = false)
        }
        return ThreadResolution("$account::auto:${anchor.take(16)}", anchor, "", reused = false)
    }

    @Synchronized
    fun remember(key: String, anchor: String, threadId: String) {
        if (key.isEmpty() || threadId.isEmpty()) return
        slots.remove(key)
        slots[key] = Slot(threadId, anchor)
    }

    @Synchronized
    fun forget(key: String) {
        slots.remove(key)
    }
}

private class UpstreamTurn(
    val reader: UpstreamTurnReader,
    val connection: java.net.HttpURLConnection,
    val first: J?,
) {
    fun close() {
        reader.close()
        try {
            connection.disconnect()
        } catch (_: Exception) {
        }
    }
}

private sealed class TurnOpen {
    data class Ready(val turn: UpstreamTurn) : TurnOpen()
    data class Pass(val status: Int, val contentType: String, val body: ByteArray, val kept: Boolean) : TurnOpen()
}

private class TurnBusinessException(val business: BusinessError) : Exception(business.message)

private fun plainContentOf(content: J?): String {
    if (content is J.Str) return content.value
    if (content !is J.Arr) return ""
    val sb = StringBuilder()
    for (part in content.items) {
        if (part !is J.Obj) continue
        when (part.str("type")) {
            "text" -> sb.append(part.str("text"))
            "image_url" -> {
                val raw = part.field("image_url")
                sb.append(if (raw is J.Str) raw.value else raw?.str("url").orEmpty())
            }
            "image" -> {
                val source = part.field("source")
                if (source?.str("type") == "url") sb.append(source.str("url")) else sb.append("[image]")
            }
        }
    }
    return sb.toString()
}

/** 系统提示词常带动态日期/工具状态，不能作为自动会话身份；首条用户消息才稳定。 */
internal fun conversationAnchorOf(messages: List<J>): String {
    val firstUser = messages.firstOrNull { it.str("role") == "user" }
        ?.field("content")?.let { plainContentOf(it) }.orEmpty()
    return stringHash(firstUser)
}

class Engine(
    private val config: EngineConfig,
    private val credentialProvider: (String?) -> Credential?,
    private val onLog: (GatewayLog) -> Unit,
    private val onSignInExpired: (String) -> Unit,
    private val onDebug: (String) -> Unit = {},
) {
    val stats = GatewayStats()

    private val conversations = ConversationRegistry()
    private val activeTurns = LinkedHashMap<Long, UpstreamTurn>()
    private val cancelExecutor = Executors.newSingleThreadExecutor()
    private var turnSequence = 0L

    @Volatile
    private var shuttingDown = false

    fun models(): Outcome = Outcome(
        status = 200,
        contentType = "application/json; charset=utf-8",
        body = ModelCatalog.openAiList(System.currentTimeMillis() / 1000).toJson().toByteArray(Charsets.UTF_8),
    )

    fun shutdown() {
        shuttingDown = true
        synchronized(activeTurns) {
            for (turn in activeTurns.values) {
                try {
                    turn.close()
                } catch (_: Exception) {
                }
            }
            activeTurns.clear()
        }
        cancelExecutor.shutdownNow()
    }

    fun chat(
        body: J,
        sessionId: String,
        streamHint: Boolean? = null,
        newConversation: Boolean = false,
        accountHint: String = "",
    ): Outcome {
        val credential = credentialProvider(accountHint)
            ?: return errorOutcome(401, "未登录（本地策略）", signIn = "expired")

        val startedAt = System.nanoTime()
        val messages = (body.field("messages") as? J.Arr)?.items ?: emptyList()
        val tools = (body.field("tools") as? J.Arr)?.items ?: emptyList()
        val toolChoice = body.field("tool_choice")
        val allowedToolNames = toolNamesOf(tools)
        // 工具结果回合也必须继续解析：客户端的 agent 流程是多步的，
        // 上一轮调用完工具后模型往往接着调下一个工具，漏解析就会把 JSON 当正文吐出去。
        val toolParsingEnabled = tools.isNotEmpty() &&
            !(toolChoice is J.Str && toolChoice.value.trim() == "none")
        val model = body.str("model").ifEmpty { ModelCatalog.DEFAULT_MODEL }
        val streaming = streamHint ?: (body.field("stream").asBoolOrNull() ?: true)
        val lastUserText = messages.mapNotNull { message ->
            if (message.str("role") == "user") plainContentOf(message.field("content")) else null
        }.lastOrNull().orEmpty()
        val anchor = conversationAnchorOf(messages)

        var conversationReused = false
        var statusForLog = 200
        var errorForLog = ""
        var promptTokens = 0
        var completionTokens = 0
        var streamingStarted = false

        stats.total.incrementAndGet()
        stats.active.incrementAndGet()

        try {
            val prompt = try {
                buildPrompt(
                    messages = messages,
                    uploader = { bytes, mime -> Upstream.uploadImage(bytes, mime, credential) },
                    tools = tools,
                    toolChoice = toolChoice,
                )
            } catch (error: ChatRequestException) {
                statusForLog = error.status
                errorForLog = error.message.orEmpty()
                return errorOutcome(error.status, error.message.orEmpty())
            } catch (error: UpstreamException) {
                statusForLog = error.status
                errorForLog = error.message.orEmpty()
                if (error.signIn == "expired") onSignInExpired(credential.uid)
                return errorOutcome(error.status, error.message.orEmpty(), error.signIn)
            }

            val userTurns = messages.count { it.str("role") == "user" }
            val hasHistory = userTurns > 1 || messages.any { it.str("role") == "assistant" }
            val resolvedThread = conversations.resolve(
                accountId = credential.uid,
                sessionId = sessionId,
                anchor = anchor,
                hasHistory = hasHistory,
                continueDefault = config.continueSingleMessage,
                forceNew = newConversation,
            )
            val threadKey = resolvedThread.key
            var threadId = resolvedThread.threadId

            val opened = try {
                openTurn(credential, threadId, if (threadId.isNotEmpty()) prompt.threadText else prompt.prompt, model)
            } catch (error: TurnBusinessException) {
                if (error.business.retcode == 11510 && threadId.isNotEmpty()) {
                    conversations.forget(threadKey)
                    threadId = ""
                    openTurn(credential, "", prompt.prompt, model)
                } else {
                    throw error
                }
            } catch (error: UpstreamException) {
                statusForLog = error.status
                errorForLog = error.message.orEmpty()
                if (error.signIn == "expired") onSignInExpired(credential.uid)
                return errorOutcome(error.status, error.message.orEmpty(), error.signIn)
            }

            conversationReused = opened is TurnOpen.Ready && threadId.isNotEmpty()

            when (opened) {
                is TurnOpen.Pass -> {
                    statusForLog = opened.status
                    errorForLog = if (opened.status in 200..299) "" else "上游 HTTP ${opened.status}"
                    if (opened.status == 401) onSignInExpired(credential.uid)
                    return Outcome(
                        status = opened.status,
                        contentType = opened.contentType.ifEmpty { "text/plain; charset=utf-8" },
                        headers = if (opened.kept) mapOf("X-Magpie-Sign-In" to "kept") else emptyMap(),
                        body = opened.body,
                    )
                }
                is TurnOpen.Ready -> Unit
            }
            val ready = opened as TurnOpen.Ready
            val turn = ready.turn
            val completionId = "chatcmpl-" + randomHex(12)
            val created = System.currentTimeMillis() / 1000
            val turnKey = synchronized(activeTurns) {
                turnSequence += 1
                activeTurns[turnSequence] = turn
                turnSequence
            }

            if (!streaming) {
                try {
                    val state = EventState()
                    turn.first?.let { state.apply(it) }
                    var knownThread = ""
                    if (state.threadId.isNotEmpty()) {
                        knownThread = state.threadId
                        rememberThread(threadKey, anchor, knownThread)
                    }
                    while (!state.finished && state.error == null) {
                        when (val frame = turn.reader.next()) {
                            is UpstreamFrame.End -> break
                            is UpstreamFrame.Business -> {
                                state.error = frame.error
                                break
                            }
                            is UpstreamFrame.Payload -> {
                                state.apply(frame.payload)
                                if (state.threadId.isNotEmpty() && state.threadId != knownThread) {
                                    knownThread = state.threadId
                                    rememberThread(threadKey, anchor, knownThread)
                                }
                            }
                        }
                    }
                    val error = state.error
                    if (error != null) {
                        statusForLog = error.status
                        errorForLog = error.message
                        if (error.signIn == "expired") onSignInExpired(credential.uid)
                        return errorOutcome(error.status, error.message, error.signIn)
                    }
                    val parsed = if (toolParsingEnabled) {
                        parseToolCallText(state.text, allowedToolNames, prompt.toolRequestId)
                    } else {
                        ParsedTextResult(state.text, emptyList())
                    }
                    promptTokens = state.usage?.inputTokens ?: 0
                    completionTokens = state.usage?.outputTokens ?: 0
                    val response = completionOf(
                        completionId = completionId,
                        created = created,
                        model = model,
                        content = parsed.content,
                        reasoning = state.reasoning,
                        toolCalls = parsed.toolCalls,
                        usage = state.usage,
                    )
                    statusForLog = 200
                    return Outcome(
                        status = 200,
                        contentType = "application/json; charset=utf-8",
                        headers = conversationHeaders(conversationReused),
                        body = response.toJson().toByteArray(Charsets.UTF_8),
                    )
                } finally {
                    synchronized(activeTurns) { activeTurns.remove(turnKey) }
                    turn.close()
                }
            }

            streamingStarted = true
            val streamClaimed = java.util.concurrent.atomic.AtomicBoolean(false)
            return Outcome(
                status = 200,
                contentType = "text/event-stream; charset=utf-8",
                headers = conversationHeaders(conversationReused) +
                    mapOf("Cache-Control" to "no-cache", "X-Accel-Buffering" to "no"),
                body = null,
                onDrop = {
                    // 客户端在响应头发出前就断开：streamer 不会被调用，这里补做清理。
                    if (streamClaimed.compareAndSet(false, true)) {
                        synchronized(activeTurns) { activeTurns.remove(turnKey) }
                        turn.close()
                        stats.active.decrementAndGet()
                        stats.failure.incrementAndGet()
                        onLog(
                            GatewayLog(
                                at = System.currentTimeMillis(),
                                model = model,
                                status = 499,
                                durationMs = (System.nanoTime() - startedAt) / 1_000_000,
                                stream = true,
                                promptTokens = 0,
                                completionTokens = 0,
                                preview = lastUserText.take(96),
                                error = "客户端已断开",
                            ),
                        )
                    }
                },
                streamer = { sink ->
                    streamClaimed.set(true)
                    var currentThread = threadId
                    var cancelSent = false
                    val requestCancel = {
                        if (!cancelSent) {
                            cancelSent = true
                            if (currentThread.isNotEmpty()) {
                                cancelExecutor.execute { Upstream.cancel(credential, currentThread) }
                            }
                        }
                    }
                    val toolParser = if (toolParsingEnabled) {
                        ToolCallTextParser(allowedToolNames, prompt.toolRequestId)
                    } else {
                        null
                    }
                    var toolCallIndex = 0
                    var emitted = 0L

                    fun emitRaw(text: String) {
                        emitted += sink.write(text).toLong()
                    }

                    fun emitContent(text: String) {
                        if (text.isNotEmpty()) {
                            emitRaw(chunkOf(completionId, created, model, jobj("content" to jstr(text)), null))
                        }
                    }

                    fun emitReasoning(text: String) {
                        if (text.isNotEmpty()) {
                            emitRaw(chunkOf(completionId, created, model, jobj("reasoning_content" to jstr(text)), null))
                        }
                    }

                    fun emitCall(call: ParsedToolCall) {
                        val delta = jobj(
                            "tool_calls" to jarr(
                                jobj(
                                    "index" to jnum(toolCallIndex),
                                    "id" to jstr(call.id),
                                    "type" to jstr("function"),
                                    "function" to jobj(
                                        "name" to jstr(call.name),
                                        "arguments" to jstr(call.arguments),
                                    ),
                                ),
                            ),
                        )
                        toolCallIndex += 1
                        emitRaw(chunkOf(completionId, created, model, delta, null))
                    }

                    fun emitEvents(events: List<ToolEvent>) {
                        for (event in events) {
                            when (event) {
                                is ToolEvent.Text -> emitContent(event.text)
                                is ToolEvent.Call -> emitCall(event.call)
                            }
                        }
                    }

                    fun feedText(text: String) {
                        if (toolParser == null) {
                            emitContent(text)
                            return
                        }
                        // 解析器内部只在可能构成工具调用时缓冲，普通文本照常逐块转发
                        emitEvents(toolParser.push(text))
                    }

                    fun finishParsing() {
                        toolParser?.let { emitEvents(it.end()) }
                    }

                    val state = EventState(
                        collectContent = false,
                        onText = { feedText(it) },
                        onReasoning = { emitReasoning(it) },
                        onThread = { id ->
                            currentThread = id
                            rememberThread(threadKey, anchor, id)
                        },
                        onCredits = { value -> onDebug("积分 ${value?.toJson().orEmpty()}") },
                    )

                    try {
                        turn.first?.let { state.apply(it) }
                        while (!state.finished && state.error == null) {
                            when (val frame = turn.reader.next()) {
                                is UpstreamFrame.End -> break
                                is UpstreamFrame.Business -> {
                                    state.error = frame.error
                                    break
                                }
                                is UpstreamFrame.Payload -> state.apply(frame.payload)
                            }
                        }
                        val error = state.error
                        if (error == null) {
                            finishParsing()
                            emitRaw(
                                chunkOf(
                                    completionId,
                                    created,
                                    model,
                                    J.Obj(),
                                    if (toolCallIndex > 0) "tool_calls" else "stop",
                                ),
                            )
                            state.usage?.let { usage ->
                                promptTokens = usage.inputTokens
                                completionTokens = usage.outputTokens
                                emitRaw(usageChunkOf(completionId, created, model, usage))
                            }
                            emitRaw("data: [DONE]\n\n")
                            statusForLog = 200
                            errorForLog = ""
                        } else {
                            statusForLog = error.status
                            errorForLog = error.message
                            if (error.signIn == "expired") onSignInExpired(credential.uid)
                            emitRaw(errorChunkOf(error.message))
                            emitRaw("data: [DONE]\n\n")
                        }
                    } catch (timeout: SocketTimeoutException) {
                        statusForLog = 504
                        errorForLog = "本地策略：上游 ${config.idleTimeoutMs / 1000} 秒没有数据"
                        try {
                            emitRaw(errorChunkOf(errorForLog))
                            emitRaw("data: [DONE]\n\n")
                        } catch (_: IOException) {
                        }
                    } catch (io: IOException) {
                        statusForLog = 499
                        errorForLog = "客户端已断开"
                        requestCancel()
                    } catch (error: Exception) {
                        statusForLog = 502
                        errorForLog = error.message ?: error.javaClass.simpleName
                        try {
                            emitRaw(errorChunkOf(errorForLog))
                            emitRaw("data: [DONE]\n\n")
                        } catch (_: IOException) {
                        }
                    } finally {
                        synchronized(activeTurns) { activeTurns.remove(turnKey) }
                        turn.close()
                        promptTokens = state.usage?.inputTokens ?: 0
                        completionTokens = state.usage?.outputTokens ?: 0
                        stats.bytesOut.addAndGet(emitted)
                        stats.active.decrementAndGet()
                        stats.lastLatencyMs = (System.nanoTime() - startedAt) / 1_000_000
                        if (statusForLog == 200 && errorForLog.isEmpty()) stats.success.incrementAndGet()
                        else stats.failure.incrementAndGet()
                        onLog(
                            GatewayLog(
                                at = System.currentTimeMillis(),
                                model = model,
                                status = statusForLog,
                                durationMs = (System.nanoTime() - startedAt) / 1_000_000,
                                stream = true,
                                promptTokens = promptTokens,
                                completionTokens = completionTokens,
                                preview = lastUserText.take(96),
                                error = errorForLog,
                            ),
                        )
                    }
                },
            )
        } finally {
            if (!streamingStarted) {
                stats.active.decrementAndGet()
                stats.lastLatencyMs = (System.nanoTime() - startedAt) / 1_000_000
                if (statusForLog == 200 && errorForLog.isEmpty()) stats.success.incrementAndGet()
                else stats.failure.incrementAndGet()
                onLog(
                    GatewayLog(
                        at = System.currentTimeMillis(),
                        model = model,
                        status = statusForLog,
                        durationMs = (System.nanoTime() - startedAt) / 1_000_000,
                        stream = streaming,
                        promptTokens = promptTokens,
                        completionTokens = completionTokens,
                        preview = lastUserText.take(96),
                        error = errorForLog,
                    ),
                )
            }
        }
    }

    private fun rememberThread(key: String, anchor: String, threadId: String) {
        conversations.remember(key, anchor, threadId)
    }

    private fun openTurn(credential: Credential, threadId: String, text: String, model: String): TurnOpen {
        val raw = Upstream.openSse(Tdocs.CHAT_PATH, chatBodyOf(threadId, text, model), credential, config.idleTimeoutMs)
        if (raw.status !in 200..299) {
            val kept = raw.status == 401 || raw.status == 402
            raw.close()
            return TurnOpen.Pass(raw.status, raw.contentType, raw.errorBody ?: ByteArray(0), kept)
        }
        val stream = raw.input ?: run {
            raw.close()
            throw UpstreamException("上游返回空事件流（本地策略）", status = 502)
        }
        val reader = InputStreamReader(stream, Charsets.UTF_8)
        val firstBuffer = CharArray(4096)
        val firstCount = try {
            reader.read(firstBuffer)
        } catch (error: SocketTimeoutException) {
            raw.close()
            throw UpstreamException("本地策略：上游 ${config.idleTimeoutMs / 1000} 秒没有数据", status = 504)
        } catch (error: IOException) {
            raw.close()
            throw UpstreamException("连接 ${Tdocs.PROVIDER_NAME} 失败：${error.message}", status = 502)
        }
        if (firstCount < 0) {
            raw.close()
            throw UpstreamException("上游返回空事件流（本地策略）", status = 502)
        }
        val firstText = String(firstBuffer, 0, firstCount)
        val looksJson = raw.contentType.contains("json", ignoreCase = true) ||
            firstText.removePrefix("\uFEFF").trimStart().startsWith("{")
        if (looksJson) {
            val all = StringBuilder(firstText)
            try {
                val buffer = CharArray(8192)
                while (true) {
                    val read = reader.read(buffer)
                    if (read < 0) break
                    all.append(String(buffer, 0, read))
                }
            } catch (error: SocketTimeoutException) {
                raw.close()
                throw UpstreamException("本地策略：上游 ${config.idleTimeoutMs / 1000} 秒没有数据", status = 504)
            } catch (error: IOException) {
                raw.close()
                throw UpstreamException("连接 ${Tdocs.PROVIDER_NAME} 失败：${error.message}", status = 502)
            }
            val payload = JsonParser.parseOrNull(all.toString().removePrefix("\uFEFF"))
            val business = businessErrorOf(payload)
            raw.close()
            if (business != null) throw TurnBusinessException(business)
            throw UpstreamException("上游返回 JSON 而不是事件流（本地策略）", status = 502)
        }

        val turnReader = UpstreamTurnReader(reader, firstText.removePrefix("\uFEFF"))
        val firstFrame = try {
            turnReader.next()
        } catch (error: SocketTimeoutException) {
            raw.close()
            throw UpstreamException("本地策略：上游 ${config.idleTimeoutMs / 1000} 秒没有数据", status = 504)
        } catch (error: IOException) {
            raw.close()
            throw UpstreamException("连接 ${Tdocs.PROVIDER_NAME} 失败：${error.message}", status = 502)
        }
        return when (firstFrame) {
            is UpstreamFrame.Business -> {
                raw.close()
                throw TurnBusinessException(firstFrame.error)
            }
            is UpstreamFrame.End -> {
                raw.close()
                throw UpstreamException("上游返回空事件流（本地策略）", status = 502)
            }
            is UpstreamFrame.Payload -> TurnOpen.Ready(UpstreamTurn(turnReader, raw.connection, firstFrame.payload))
        }
    }

    private fun chatBodyOf(threadId: String, text: String, model: String): J {
        val body = jobj(
            "thread_id" to jstr(threadId),
            "messages" to jarr(
                jobj(
                    "role" to jstr("user"),
                    "content_parts" to jarr(jobj("type" to jstr("text"), "text" to jstr(text))),
                ),
            ),
            "contexts" to jarr(
                jobj(
                    "channel" to jstr("home"),
                    "params" to jstr("{\"channel\":\"home\",\"fileId\":\"\"}"),
                ),
            ),
        )
        val upstreamModel = ModelCatalog.upstreamModelId(model)
        if (upstreamModel.isNotEmpty()) body.fields["model"] = jobj("model_id" to jstr(upstreamModel))
        return body
    }

    private fun chunkOf(id: String, created: Long, model: String, delta: J, finishReason: String?): String {
        val choice = jobj("index" to jnum(0), "delta" to delta)
        choice.fields["finish_reason"] = if (finishReason != null) jstr(finishReason) else J.Null
        val payload = jobj(
            "id" to jstr(id),
            "object" to jstr("chat.completion.chunk"),
            "created" to jnum(created),
            "model" to jstr(model),
            "choices" to jarr(choice),
        )
        return "data: ${payload.toJson()}\n\n"
    }

    private fun usageChunkOf(id: String, created: Long, model: String, usage: EventState.Usage): String {
        val payload = jobj(
            "id" to jstr(id),
            "object" to jstr("chat.completion.chunk"),
            "created" to jnum(created),
            "model" to jstr(model),
            "choices" to J.Arr(),
            "usage" to usageJsonOf(usage),
        )
        return "data: ${payload.toJson()}\n\n"
    }

    private fun usageJsonOf(usage: EventState.Usage): J {
        val body = jobj(
            "prompt_tokens" to jnum(usage.inputTokens),
            "completion_tokens" to jnum(usage.outputTokens),
            "total_tokens" to jnum(usage.inputTokens + usage.outputTokens),
        )
        usage.cachedTokens?.let { cached ->
            body.fields["prompt_tokens_details"] = jobj("cached_tokens" to jnum(cached))
        }
        return body
    }

    private fun errorChunkOf(message: String): String {
        val payload = jobj("error" to jobj("message" to jstr(message), "type" to jstr("provider_error")))
        return "data: ${payload.toJson()}\n\n"
    }

    private fun completionOf(
        completionId: String,
        created: Long,
        model: String,
        content: String,
        reasoning: String,
        toolCalls: List<ParsedToolCall>,
        usage: EventState.Usage?,
    ): J {
        val message = jobj("role" to jstr("assistant"), "content" to jstr(content))
        if (reasoning.isNotEmpty()) message.fields["reasoning_content"] = jstr(reasoning)
        if (toolCalls.isNotEmpty()) {
            message.fields["tool_calls"] = J.Arr(
                toolCalls.map { call ->
                    jobj(
                        "id" to jstr(call.id),
                        "type" to jstr("function"),
                        "function" to jobj("name" to jstr(call.name), "arguments" to jstr(call.arguments)),
                    )
                }.toMutableList(),
            )
        }
        return jobj(
            "id" to jstr(completionId),
            "object" to jstr("chat.completion"),
            "created" to jnum(created),
            "model" to jstr(model),
            "choices" to jarr(
                jobj(
                    "index" to jnum(0),
                    "message" to message,
                    "finish_reason" to jstr(if (toolCalls.isNotEmpty()) "tool_calls" else "stop"),
                ),
            ),
            "usage" to (usage?.let { usageJsonOf(it) } ?: jobj(
                "prompt_tokens" to jnum(0),
                "completion_tokens" to jnum(0),
                "total_tokens" to jnum(0),
            )),
        )
    }

    private fun conversationHeaders(reused: Boolean): Map<String, String> =
        mapOf("X-Tdocs-Conversation" to if (reused) "reused" else "new")

    private fun errorOutcome(status: Int, message: String, signIn: String = ""): Outcome {
        val headers = if (signIn == "expired" || signIn == "kept") mapOf("X-Magpie-Sign-In" to signIn) else emptyMap()
        return Outcome(
            status = status,
            contentType = "application/json; charset=utf-8",
            headers = headers,
            body = openAiErrorBody(message, status).toByteArray(Charsets.UTF_8),
        )
    }
}
