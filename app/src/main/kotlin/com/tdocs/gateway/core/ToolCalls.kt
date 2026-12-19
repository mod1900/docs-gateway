package com.tdocs.gateway.core

data class ParsedToolCall(
    val id: String,
    val name: String,
    val arguments: String,
)

sealed class ToolEvent {
    data class Text(val text: String) : ToolEvent()
    data class Call(val call: ParsedToolCall) : ToolEvent()
}

fun newToolCallId(): String = "call_" + randomHex(12)

/** 上游可能用这些标签包住工具调用，全部当作文本协议处理。 */
private val TOOL_TAG_PAIRS = listOf(
    "<tool_call>" to "</tool_call>",
    "<tool_calls>" to "</tool_calls>",
    "<function_call>" to "</function_call>",
    "<function_calls>" to "</function_calls>",
)
private val TOOL_TAG_OPENS = TOOL_TAG_PAIRS.map { it.first }
private val LONGEST_TAG = TOOL_TAG_OPENS.maxOf { it.length }
private const val FENCE = "```"
private const val MAX_PENDING = 512 * 1024

private val NAME_KEYS = listOf("name", "tool", "tool_name")
private val ARG_KEYS = listOf("arguments", "parameters", "args", "input")

private fun argumentsOf(node: J?): String = when (node) {
    null -> "{}"
    is J.Str -> node.value.trim().ifEmpty { "{}" }
    is J.Null -> "{}"
    else -> node.toJson()
}

/**
 * 解析单个工具调用对象。
 *
 * 上游偶尔会漏掉 request_id，甚至把 JSON 包在 ``` 里；只要工具名在本次请求的白名单内、
 * 且带了参数，就按工具调用处理——否则模型一旦漏字段，JSON 就会原样显示在聊天里。
 * 只有当它回传了 request_id 且与本轮不一致时才拒绝，避免把历史文本里的示例当成调用。
 */
fun parseToolCallBody(body: String, allowedNames: Set<String>, requestId: String): ParsedToolCall? {
    val parsed = JsonParser.parseOrNull(body.trim()) ?: return null
    val obj = parsed as? J.Obj ?: return null
    return toolCallOfObject(obj, allowedNames, requestId)
}

private fun toolCallOfObject(obj: J.Obj, allowedNames: Set<String>, requestId: String): ParsedToolCall? {
    val fn = obj.field("function") as? J.Obj
    val holder = fn ?: obj
    val name = NAME_KEYS.firstNotNullOfOrNull { key ->
        holder.str(key).trim().ifEmpty { null }
    } ?: return null
    if (allowedNames.isNotEmpty() && name !in allowedNames) return null
    val args = ARG_KEYS.firstNotNullOfOrNull { key -> holder.field(key) } ?: return null
    if (requestId.isNotEmpty()) {
        val echoed = (obj.field(TOOL_REQUEST_ID_KEY) ?: holder.field(TOOL_REQUEST_ID_KEY)).asStringOrNull()
        if (!echoed.isNullOrBlank() && echoed.trim() != requestId) return null
    }
    return ParsedToolCall(id = newToolCallId(), name = name, arguments = argumentsOf(args))
}

/** 支持单个对象、对象数组、{"tool_calls":[...]} 三种形状。 */
private fun callsOfPayload(payload: J, allowedNames: Set<String>, requestId: String): List<ParsedToolCall> {
    val calls = ArrayList<ParsedToolCall>()
    fun add(node: J?) {
        val obj = node as? J.Obj ?: return
        toolCallOfObject(obj, allowedNames, requestId)?.let { calls.add(it) }
    }
    when (payload) {
        is J.Arr -> payload.items.forEach { add(it) }
        is J.Obj -> {
            val inner = payload.field("tool_calls") ?: payload.field("calls") ?: payload.field("function_call")
            when (inner) {
                is J.Arr -> inner.items.forEach { add(it) }
                is J.Obj -> add(inner)
                else -> add(payload)
            }
        }
        else -> return emptyList()
    }
    return calls
}

private fun callsOfText(text: String, allowedNames: Set<String>, requestId: String): List<ParsedToolCall> {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return emptyList()
    JsonParser.parseOrNull(trimmed)?.let { parsed ->
        val calls = callsOfPayload(parsed, allowedNames, requestId)
        if (calls.isNotEmpty()) return calls
    }
    // ```json ... ``` 之类的前后缀，退一步只取最外层 JSON 片段
    val start = trimmed.indexOfFirst { it == '{' || it == '[' }
    val end = trimmed.lastIndexOfAny(charArrayOf('}', ']'))
    if (start >= 0 && end > start) {
        JsonParser.parseOrNull(trimmed.substring(start, end + 1))?.let { parsed ->
            return callsOfPayload(parsed, allowedNames, requestId)
        }
    }
    return emptyList()
}

/** 整段文本就是一个工具调用对象时返回调用，否则返回 null。 */
fun jsonToolCallOf(text: String, allowedNames: Set<String>, requestId: String): ParsedToolCall? {
    val calls = callsOfText(text, allowedNames, requestId)
    return calls.firstOrNull()
}

private fun matchesIgnoreCase(text: CharSequence, at: Int, needle: String, length: Int = needle.length): Boolean {
    if (at + length > text.length) return false
    for (k in 0 until length) {
        val c = text[at + k]
        val n = needle[k]
        if (c != n && c.lowercaseChar() != n.lowercaseChar()) return false
    }
    return true
}

private fun indexOfIgnoreCase(haystack: CharSequence, needle: String, from: Int): Int {
    if (needle.isEmpty()) return from
    val last = haystack.length - needle.length
    var i = from
    while (i <= last) {
        if (matchesIgnoreCase(haystack, i, needle)) return i
        i++
    }
    return -1
}

private fun indexOfAnyTag(text: CharSequence): Int {
    var best = -1
    for (tag in TOOL_TAG_OPENS) {
        val index = indexOfIgnoreCase(text, tag, 0)
        if (index >= 0 && (best < 0 || index < best)) best = index
    }
    return best
}

/**
 * 流式工具调用解析器：同时识别 <tool_call> 标签、``` 代码块与裸 JSON。
 *
 * 普通文本立刻透传，只有可能构成工具调用的片段才短暂缓冲，因此不会牺牲首字速度。
 * 扫描直接在 StringBuilder 上进行，逐块到达的常规文本只做一次 indexOf，不复制整段缓冲。
 */
class ToolCallTextParser(private val allowedNames: Set<String>, private val requestId: String) {
    private val buffer = StringBuilder()
    private val events = ArrayList<ToolEvent>()

    private fun emitText(text: String) {
        if (text.isNotEmpty()) events.add(ToolEvent.Text(text))
    }

    private fun emitCalls(calls: List<ParsedToolCall>) {
        for (call in calls) events.add(ToolEvent.Call(call))
    }

    private fun drain(): List<ToolEvent> {
        val out = ArrayList(events)
        events.clear()
        return out
    }

    fun push(text: String): List<ToolEvent> {
        if (text.isNotEmpty()) buffer.append(text)
        scan()
        return drain()
    }

    fun end(): List<ToolEvent> {
        if (buffer.isNotEmpty()) {
            emitText(buffer.toString())
            buffer.setLength(0)
        }
        resetJsonScan()
        return drain()
    }

    private fun scan() {
        while (buffer.isNotEmpty()) {
            var head = -1
            val brace = buffer.indexOf("{")
            if (brace >= 0) head = brace
            val fence = buffer.indexOf(FENCE)
            if (fence >= 0 && (head < 0 || fence < head)) head = fence
            val tag = indexOfAnyTag(buffer)
            if (tag >= 0 && (head < 0 || tag < head)) head = tag

            if (head < 0) {
                flushPlain()
                return
            }
            if (head > 0) {
                emitText(buffer.substring(0, head))
                buffer.delete(0, head)
                resetJsonScan()
                continue
            }
            if (!consumeHead()) return
        }
    }

    /** 没有候选标记时，除了可能构成标记前缀的尾部，其余立刻输出。 */
    private fun flushPlain() {
        val len = buffer.length
        var keep = 0
        val max = minOf(len, LONGEST_TAG - 1)
        for (length in max downTo 1) {
            val startAt = len - length
            if (TOOL_TAG_OPENS.any { matchesIgnoreCase(buffer, startAt, it, length) }) {
                keep = length
                break
            }
        }
        if (keep == 0) {
            var backticks = 0
            var i = len - 1
            while (i >= 0 && buffer[i] == '`' && backticks < FENCE.length) {
                backticks++
                i--
            }
            if (backticks in 1 until FENCE.length) keep = backticks
        }
        val emitLength = len - keep
        if (emitLength > 0) {
            emitText(buffer.substring(0, emitLength))
            buffer.delete(0, emitLength)
            resetJsonScan()
        }
    }

    /** 处理缓冲区开头的候选片段；返回 false 表示还需要更多数据。 */
    private fun consumeHead(): Boolean {
        if (matchesIgnoreCase(buffer, 0, FENCE, FENCE.length)) return consumeFence()
        if (buffer[0] == '<') return consumeTag()
        if (buffer[0] == '{') return consumeJson()
        emitText(buffer.substring(0, 1))
        buffer.delete(0, 1)
        return true
    }

    private fun consumeFence(): Boolean {
        // 只接管 json 代码块；普通代码块直接透传，避免整段代码被憋着不显示
        val newline = buffer.indexOf("\n")
        if (newline < 0) return if (buffer.length < 24) false else overflow()
        val info = buffer.substring(FENCE.length, newline).trim().lowercase()
        val bodyStart = newline + 1
        var probe = bodyStart
        while (probe < buffer.length && buffer[probe].isWhitespace()) probe++
        val bodyLooksJson = probe < buffer.length && (buffer[probe] == '{' || buffer[probe] == '[')
        val langOk = info.isEmpty() || info.startsWith("json")
        if (!langOk || (probe < buffer.length && !bodyLooksJson)) {
            emitText(FENCE)
            buffer.delete(0, FENCE.length)
            return true
        }
        val close = buffer.indexOf(FENCE, bodyStart)
        if (close < 0) return overflow()
        val rawLength = close + FENCE.length
        val calls = callsOfText(buffer.substring(bodyStart, close), allowedNames, requestId)
        if (calls.isNotEmpty()) emitCalls(calls) else emitText(buffer.substring(0, rawLength))
        buffer.delete(0, rawLength)
        return true
    }

    private fun consumeTag(): Boolean {
        val pair = TOOL_TAG_PAIRS.firstOrNull { matchesIgnoreCase(buffer, 0, it.first, it.first.length) }
        if (pair == null) {
            val couldGrow = buffer.length < LONGEST_TAG && TOOL_TAG_OPENS.any { it.length >= buffer.length && matchesIgnoreCase(buffer, 0, it, buffer.length) }
            if (couldGrow) return false
            emitText(buffer.substring(0, 1))
            buffer.delete(0, 1)
            return true
        }
        val close = indexOfIgnoreCase(buffer, pair.second, pair.first.length)
        if (close < 0) return overflow()
        val rawLength = close + pair.second.length
        val calls = callsOfText(buffer.substring(pair.first.length, close), allowedNames, requestId)
        if (calls.isNotEmpty()) emitCalls(calls) else emitText(buffer.substring(0, rawLength))
        buffer.delete(0, rawLength)
        return true
    }

    private fun consumeJson(): Boolean {
        // 只有 {"xxx" 这种形状才可能是工具调用，普通花括号文本直接放行
        if (!jsonTracking) {
            var i = 1
            while (i < buffer.length && buffer[i].isWhitespace()) i++
            if (i >= buffer.length) return false
            if (buffer[i] != '"') {
                emitText(buffer.substring(0, 1))
                buffer.delete(0, 1)
                return true
            }
            startJsonScan()
        }
        val end = continueJsonScan()
        if (end < 0) return overflow()
        val raw = buffer.substring(0, end)
        val calls = callsOfText(raw, allowedNames, requestId)
        if (calls.isNotEmpty()) emitCalls(calls) else emitText(raw)
        buffer.delete(0, end)
        resetJsonScan()
        return true
    }

    private var jsonTracking = false
    private var jsonPos = 0
    private var jsonDepth = 0
    private var jsonInString = false
    private var jsonEscaped = false

    private fun startJsonScan() {
        jsonTracking = true
        jsonPos = 0
        jsonDepth = 0
        jsonInString = false
        jsonEscaped = false
    }

    private fun resetJsonScan() {
        jsonTracking = false
        jsonPos = 0
        jsonDepth = 0
        jsonInString = false
        jsonEscaped = false
    }

    /** 从上次位置继续做括号配对，返回对象结束位置（不含）或 -1。 */
    private fun continueJsonScan(): Int {
        var i = jsonPos
        val len = buffer.length
        while (i < len) {
            val ch = buffer[i]
            if (jsonInString) {
                when {
                    jsonEscaped -> jsonEscaped = false
                    ch == '\\' -> jsonEscaped = true
                    ch == '"' -> jsonInString = false
                }
            } else {
                when (ch) {
                    '"' -> jsonInString = true
                    '{' -> jsonDepth++
                    '}' -> {
                        jsonDepth--
                        if (jsonDepth == 0) {
                            jsonPos = i + 1
                            return i + 1
                        }
                    }
                }
            }
            i++
        }
        jsonPos = len
        return -1
    }

    /** 缓冲过久仍未闭合：当作普通文本放行，绝不丢内容。 */
    private fun overflow(): Boolean {
        if (buffer.length < MAX_PENDING) return false
        emitText(buffer.toString())
        buffer.setLength(0)
        resetJsonScan()
        return true
    }
}

data class ParsedTextResult(val content: String, val toolCalls: List<ParsedToolCall>)

fun parseToolCallText(text: String, allowedNames: Set<String>, requestId: String): ParsedTextResult {
    val parser = ToolCallTextParser(allowedNames, requestId)
    val events = ArrayList<ToolEvent>()
    events.addAll(parser.push(text))
    events.addAll(parser.end())
    val content = StringBuilder()
    val calls = ArrayList<ParsedToolCall>()
    for (event in events) {
        when (event) {
            is ToolEvent.Text -> content.append(event.text)
            is ToolEvent.Call -> calls.add(event.call)
        }
    }
    return ParsedTextResult(content.toString(), calls)
}

fun toolNamesOf(tools: List<J>): Set<String> {
    val names = HashSet<String>()
    for (tool in tools) {
        val name = tool.field("function")?.str("name") ?: tool.str("name")
        if (name.isNotEmpty()) names.add(name)
    }
    return names
}