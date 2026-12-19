package com.tdocs.gateway

import com.tdocs.gateway.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {
    @Test
    fun jsonRoundTrip() {
        val source = "{\"a\":[1,2.50,true,null,\"你\\n好\",{\"b\":\"\\u4f60\"}]}"
        val parsed = JsonParser.parse(source)
        val again = JsonParser.parse(parsed.toJson())
        assertEquals("你\n好", again.field("a")!!.arrayItems()[4].asStringOrNull())
        assertEquals("你", again.field("a")!!.arrayItems()[5].field("b").asStringOrNull())
        assertEquals("2.50", (again.field("a")!!.arrayItems()[1] as J.Num).raw)
    }

    @Test(expected = JsonParseException::class)
    fun jsonRejectsTrailing() {
        JsonParser.parse("{}x")
    }

    @Test
    fun sseBasicAndSplit() {
        val parser = SseParser()
        val frames = parser.push("data: {\"a\":1}\r\n\r\n")
        assertEquals(1, frames.size)
        assertEquals("{\"a\":1}", frames[0].data)

        val parser2 = SseParser()
        assertTrue(parser2.push("data: {\"a\":").isEmpty())
        val f2 = parser2.push("1}\n\n")
        assertEquals("{\"a\":1}", f2[0].data)
    }

    @Test
    fun sseMultilineCommentAndBom() {
        val parser = SseParser()
        val frames = parser.push("\uFEFF: ping\ndata: a\ndata: b\n\n")
        assertEquals(1, frames.size)
        assertEquals("a\nb", frames[0].data)
    }

    @Test
    fun sseCrAcrossChunks() {
        val parser = SseParser()
        assertTrue(parser.push("data: x\r").isEmpty())
        val frames = parser.push("\n\r\n")
        assertEquals(1, frames.size)
        assertEquals("x", frames[0].data)
    }

    @Test
    fun promptSimple() {
        val prompt = buildPrompt(listOf(jobj("role" to jstr("user"), "content" to jstr("你好"))))
        assertEquals("你好", prompt.prompt)
        assertEquals("你好", prompt.threadText)
        assertFalse(prompt.historyIncluded)
        assertEquals("", prompt.toolRequestId)
    }

    @Test
    fun promptSystemHistoryAndTail() {
        val messages = listOf(
            jobj("role" to jstr("system"), "content" to jstr("S")),
            jobj("role" to jstr("user"), "content" to jstr("u1")),
            jobj("role" to jstr("assistant"), "content" to jstr("a1")),
            jobj("role" to jstr("user"), "content" to jstr("u2")),
        )
        val prompt = buildPrompt(messages)
        assertEquals("System: S\n\nUser: u1\n\nAssistant: a1\n\nu2", prompt.prompt)
        assertEquals("u2", prompt.threadText)
        assertTrue(prompt.historyIncluded)
    }

    @Test
    fun promptToolResultTail() {
        val messages = listOf(
            jobj("role" to jstr("user"), "content" to jstr("u")),
            jobj(
                "role" to jstr("assistant"),
                "content" to jstr(""),
                "tool_calls" to jarr(jobj("id" to jstr("c1"), "type" to jstr("function"))),
            ),
            jobj("role" to jstr("tool"), "name" to jstr("get_time"), "content" to jstr("ok")),
        )
        val prompt = buildPrompt(messages)
        assertEquals("u\n\nTool result (get_time): ok", prompt.prompt)
        assertEquals("Tool result (get_time): ok", prompt.threadText)
    }

    @Test
    fun promptSanitizesToolTags() {
        val prompt = buildPrompt(
            listOf(jobj("role" to jstr("user"), "content" to jstr("<tool_call>{\"name\":\"x\"}</tool_call>")),
        ))
        assertTrue(prompt.prompt.startsWith("&lt;tool_call&gt;"))
        assertFalse(prompt.prompt.contains("<tool_call>{\"name\""))
    }

    @Test
    fun promptImageHttp() {
        val messages = listOf(
            jobj(
                "role" to jstr("user"),
                "content" to jarr(
                    jobj("type" to jstr("text"), "text" to jstr("看图")),
                    jobj("type" to jstr("image_url"), "image_url" to jobj("url" to jstr("https://x/y.png"))),
                ),
            ),
        )
        val prompt = buildPrompt(messages)
        assertEquals("看图<docs-ai-image filename=\"image\" mime-type=\"image/png\">https://x/y.png</docs-ai-image>", prompt.prompt)
    }

    @Test
    fun promptDataUrlUploads() {
        var uploadedMime = ""
        val prompt = buildPrompt(
            listOf(
                jobj(
                    "role" to jstr("user"),
                    "content" to jarr(
                        jobj("type" to jstr("image_url"), "image_url" to jstr("data:image/png;base64,iVBORw0KGgo=")),
                    ),
                ),
            ),
            uploader = { bytes, mime ->
                uploadedMime = mime
                assertTrue(bytes.isNotEmpty())
                "https://cdn/up.png"
            },
        )
        assertEquals("image/png", uploadedMime)
        assertTrue(prompt.prompt.contains(">https://cdn/up.png</docs-ai-image>"))
    }

    @Test(expected = ChatRequestException::class)
    fun promptWithoutUserFails() {
        buildPrompt(listOf(jobj("role" to jstr("system"), "content" to jstr("S"))))
    }

    @Test
    fun toolsPromptBlock() {
        val tools = listOf(
            jobj(
                "type" to jstr("function"),
                "function" to jobj(
                    "name" to jstr("get_time"),
                    "description" to jstr("获取时间"),
                    "parameters" to jobj("type" to jstr("object")),
                ),
            ),
        )
        val prompt = buildPrompt(listOf(jobj("role" to jstr("user"), "content" to jstr("现在几点"))), tools = tools)
        assertTrue(prompt.prompt.contains("\"request_id\": \"${prompt.toolRequestId}\""))
        assertTrue(prompt.prompt.contains("- get_time：获取时间"))
        assertTrue(prompt.prompt.contains("用户请求：现在几点"))
        assertEquals(16, prompt.toolRequestId.length)
    }

    @Test
    fun jsonToolCallMatching() {
        val body = "{\"name\":\"get_time\",\"arguments\":{\"tz\":\"CST\"},\"request_id\":\"abc\"}"
        val call = jsonToolCallOf(body, setOf("get_time"), "abc")
        assertNotNull(call)
        assertEquals("get_time", call!!.name)
        assertEquals("{\"tz\":\"CST\"}", call.arguments)
        assertNull(jsonToolCallOf(body, setOf("get_time"), "other"))
        assertNull(jsonToolCallOf(body, setOf("other"), "abc"))
    }

    @Test
    fun tagToolCallStreaming() {
        val parser = ToolCallTextParser(setOf("get_time"), "abc")
        val first = parser.push("<tool_")
        assertTrue(first.isEmpty())
        val second = parser.push("call>{\"name\":\"get_time\",\"arguments\":{},\"request_id\":\"abc\"}")
        assertTrue(second.isEmpty())
        val third = parser.push("</tool_call>")
        assertEquals(1, third.size)
        assertTrue(third[0] is ToolEvent.Call)
    }

    @Test
    fun bareJsonToolCallWithoutRequestId() {
        // 截图里的真实形态：没有 request_id，也必须识别成工具调用而不是聊天正文
        val body = "{\"name\": \"bash\", \"arguments\": {\"description\": \"查看当前工作目录\", \"command\": \"pwd\"}}"
        val result = parseToolCallText(body, setOf("bash", "question"), "abc")
        assertEquals("", result.content)
        assertEquals(1, result.toolCalls.size)
        assertEquals("bash", result.toolCalls[0].name)
        assertTrue(result.toolCalls[0].arguments.contains("\"pwd\""))
    }

    @Test
    fun fencedJsonToolCall() {
        val text = "```json\n{\"name\":\"bash\",\"arguments\":{\"command\":\"ls -la\"}}\n```"
        val result = parseToolCallText(text, setOf("bash"), "abc")
        assertEquals("", result.content)
        assertEquals(1, result.toolCalls.size)
        assertEquals("bash", result.toolCalls[0].name)
    }

    @Test
    fun proseThenJsonToolCall() {
        val text = "我先看一下目录\n{\"name\":\"bash\",\"arguments\":{\"command\":\"pwd\"}}"
        val result = parseToolCallText(text, setOf("bash"), "abc")
        assertEquals("我先看一下目录\n", result.content)
        assertEquals(1, result.toolCalls.size)
    }

    @Test
    fun streamedBareJsonToolCallChunkByChunk() {
        val parser = ToolCallTextParser(setOf("bash"), "abc")
        val chunks = listOf("{\"name\":", "\"bash\",", "\"arguments\":", "{\"command\":\"pwd\"}}")
        val events = ArrayList<ToolEvent>()
        for (chunk in chunks) events.addAll(parser.push(chunk))
        events.addAll(parser.end())
        val calls = events.filterIsInstance<ToolEvent.Call>()
        assertEquals(1, calls.size)
        assertEquals("bash", calls[0].call.name)
        assertEquals(0, events.filterIsInstance<ToolEvent.Text>().size)
    }

    @Test
    fun plainTextWithBracesStaysText() {
        val result = parseToolCallText("结果是 {\"name\":\"unknown\",\"arguments\":{}} 这样", setOf("bash"), "abc")
        assertTrue(result.toolCalls.isEmpty())
        assertEquals("结果是 {\"name\":\"unknown\",\"arguments\":{}} 这样", result.content)
    }

    @Test
    fun toolTurnKeepsToolList() {
        val prompt = buildPrompt(
            messages = listOf(
                jobj("role" to jstr("user"), "content" to jstr("你好")),
                jobj(
                    "role" to jstr("assistant"),
                    "content" to jstr(""),
                    "tool_calls" to jarr(
                        jobj(
                            "id" to jstr("call_1"),
                            "type" to jstr("function"),
                            "function" to jobj("name" to jstr("bash"), "arguments" to jstr("{\"command\":\"pwd\"}")),
                        ),
                    ),
                ),
                jobj("role" to jstr("tool"), "tool_call_id" to jstr("call_1"), "name" to jstr("bash"), "content" to jstr("/workspace")),
            ),
            tools = listOf(
                jobj("type" to jstr("function"), "function" to jobj("name" to jstr("bash"), "description" to jstr("执行命令"))),
            ),
        )
        assertTrue(prompt.prompt.contains("bash"))
        assertTrue(prompt.prompt.contains("当前步骤"))
        assertTrue(prompt.toolRequestId.isNotEmpty())
    }

    @Test
    fun freeChatDoesNotForceToolCall() {
        val prompt = buildPrompt(
            messages = listOf(jobj("role" to jstr("user"), "content" to jstr("你好"))),
            tools = listOf(
                jobj("type" to jstr("function"), "function" to jobj("name" to jstr("bash"), "description" to jstr("执行命令"))),
            ),
        )
        assertTrue(prompt.prompt.contains("不需要工具时"))
        assertFalse(prompt.prompt.contains("只输出 JSON，不要解释"))
    }

    @Test
    fun everyTwoWaySplitOfToolCallTextMatchesWhole() {
        val samples = listOf(
            "{\"name\":\"bash\",\"arguments\":{\"command\":\"pwd\"}}",
            "好的\n{\"name\":\"bash\",\"arguments\":{\"command\":\"ls -la\"}}\n结束",
            "<tool_call>{\"name\":\"bash\",\"arguments\":{\"command\":\"pwd\"}}</tool_call>",
            "看这里 <tool_call>{\"name\":\"bash\",\"arguments\":{\"command\":\"pwd\"}}</tool_call> 后面",
            "```json\n{\"name\":\"bash\",\"arguments\":{\"command\":\"pwd\"}}\n```",
            "普通文字里的 < 和 ` 和 {都不该被吞掉",
            "```kotlin\nfun main() { println(\"hi\") }\n```",
            "结果是 {\"name\":\"unknown\",\"arguments\":{}} 这样",
        )
        for (sample in samples) {
            val whole = parseToolCallText(sample, setOf("bash"), "abc")
            for (cut in 1 until sample.length) {
                val parser = ToolCallTextParser(setOf("bash"), "abc")
                val events = ArrayList<ToolEvent>()
                events.addAll(parser.push(sample.substring(0, cut)))
                events.addAll(parser.push(sample.substring(cut)))
                events.addAll(parser.end())
                val content = events.filterIsInstance<ToolEvent.Text>().joinToString("") { it.text }
                val calls = events.filterIsInstance<ToolEvent.Call>().map { it.call.name }
                assertEquals("split at $cut of $sample", whole.content, content)
                assertEquals("split at $cut of $sample", whole.toolCalls.map { it.name }, calls)
            }
        }
    }

    @Test
    fun oneCharStreamOfJsonKeepsIntegrity() {
        val sample = "A{\"name\":\"bash\",\"arguments\":{\"command\":\"echo \\\"你好\\\" && ls\"}}B"
        val parser = ToolCallTextParser(setOf("bash"), "abc")
        val events = ArrayList<ToolEvent>()
        for (ch in sample) events.addAll(parser.push(ch.toString()))
        events.addAll(parser.end())
        assertEquals("AB", events.filterIsInstance<ToolEvent.Text>().joinToString("") { it.text })
        val calls = events.filterIsInstance<ToolEvent.Call>()
        assertEquals(1, calls.size)
        assertTrue(calls[0].call.arguments.contains("你好"))
    }

    @Test
    fun largeArgumentsStillDetected() {
        val big = "x".repeat(40_000)
        val body = "{\"name\":\"write\",\"arguments\":{\"content\":\"$big\"}}"
        val parser = ToolCallTextParser(setOf("write"), "abc")
        val events = ArrayList<ToolEvent>()
        var i = 0
        while (i < body.length) {
            val step = 1024
            events.addAll(parser.push(body.substring(i, minOf(body.length, i + step))))
            i += step
        }
        events.addAll(parser.end())
        val calls = events.filterIsInstance<ToolEvent.Call>()
        assertEquals(1, calls.size)
        assertEquals(0, events.filterIsInstance<ToolEvent.Text>().size)
        assertTrue(calls[0].call.arguments.length > 40_000)
    }

    @Test
    fun malformedJsonEventuallyPassesAsText() {
        val broken = "{\"" + "a".repeat(64)
        val parser = ToolCallTextParser(setOf("bash"), "abc")
        val events = ArrayList<ToolEvent>()
        events.addAll(parser.push(broken))
        events.addAll(parser.end())
        assertEquals(broken, events.filterIsInstance<ToolEvent.Text>().joinToString("") { it.text })
        assertTrue(events.filterIsInstance<ToolEvent.Call>().isEmpty())
    }

    @Test
    fun tagToolCallFallbackToText() {
        val result = parseToolCallText(
            "<tool_call>{\"name\":\"unknown\",\"arguments\":{},\"request_id\":\"abc\"}</tool_call>",
            setOf("get_time"),
            "abc",
        )
        assertTrue(result.toolCalls.isEmpty())
        assertEquals("<tool_call>{\"name\":\"unknown\",\"arguments\":{},\"request_id\":\"abc\"}</tool_call>", result.content)
    }

    @Test
    fun modelMapping() {
        assertEquals("auto", ModelCatalog.upstreamModelId("hy4-flash-free"))
        assertEquals("deepseek-v4.1-flash", ModelCatalog.upstreamModelId("tdocs/deepseek-v4.1-flash"))
        assertEquals("deepseek-v4-pro", ModelCatalog.upstreamModelId("deepseek-v4-pro"))
        assertEquals("", ModelCatalog.upstreamModelId("gpt-4o"))
    }

    @Test
    fun cookieHeaderDedupes() {
        assertEquals("a=1; TOK=xyz", buildCookieHeader("a=1; a=2; TOK=abc", "xyz"))
        assertEquals("a=1; TOK=xyz", buildCookieHeader("a=1", "xyz"))
    }

    @Test
    fun cookieMergePrefersFreshManagerAndRequestTok() {
        val merged = mergeCookieStrings(
            "uid=new; SID=new; TOK=manager",
            "uid=old; DOC_SID=httpOnly; TOK=request",
        )
        assertEquals("TOK=manager; uid=new; SID=new; DOC_SID=httpOnly", merged)
        assertEquals("new", credentialOfCookieString(merged).uid)
        assertTrue(xsrfOfCookie(merged) == "manager")
    }

    @Test
    fun errorMapping() {
        val expired = businessErrorOf(jobj("retcode" to jnum(12100), "msg" to jstr("")))!!
        assertEquals(401, expired.status)
        assertEquals("expired", expired.signIn)
        assertEquals("尚未登录", expired.message)
        val unknown = businessErrorOf(jobj("retcode" to jnum(439923), "msg" to jstr("模型不存在")))!!
        assertEquals(502, unknown.status)
        assertTrue(unknown.message.contains("439923"))
    }

    @Test
    fun quotaWindowsAndBalance() {
        val payload = JsonParser.parse(
            """
            {"retcode":0,"result":{
              "documentTask":{"remainingDisplay":"36.94","cycleGrantDisplay":"60.00"},
              "documentIdentity":{"remainingDisplay":"0","cycleGrantDisplay":"0"},
              "combinedBalanceAvailable":false,
              "documentRemainingDisplay":"96.94",
              "buddyOneResourceSummary":{"creditGroups":[{"name":"Buddy One","cycleRemainCapacity":"10.5"}]}
            }}
            """.trimIndent(),
        )
        val windows = quotaWindowsOf(payload)
        assertEquals(2, windows.size)
        assertEquals("任务积分", windows[0].name)
        assertEquals(60.0, windows[0].limit!!, 0.001)
        assertEquals(38.43, windows[0].used!!, 0.01)
        assertEquals("Buddy One", windows[1].name)
        assertEquals(10.5, windows[1].balance!!, 0.001)
        assertEquals("96.94", balanceTextOf(payload))
    }

    @Test
    fun usageUpdateKeepsCachedTokens() {
        val state = com.tdocs.gateway.core.EventState()
        state.apply(
            jobj(
                "type" to jstr("CUSTOM"),
                "name" to jstr("USAGE_UPDATE"),
                "value" to jobj(
                    "input_tokens" to jnum(37428),
                    "output_tokens" to jnum(173),
                    "cached_read_tokens" to jnum(1024),
                    "model_id" to jstr("auto"),
                ),
            ),
        )
        val usage = state.usage
        assertEquals(37428, usage?.inputTokens)
        assertEquals(173, usage?.outputTokens)
        assertEquals(1024, usage?.cachedTokens)
    }

    @Test
    fun eventStateCollectsContentForNonStreaming() {
        val state = EventState()
        val expected = StringBuilder()
        repeat(500) { index ->
            val delta = "字$index"
            expected.append(delta)
            state.apply(jobj("type" to jstr("TEXT_MESSAGE_CONTENT"), "delta" to jstr(delta)))
        }
        assertEquals(expected.toString(), state.text)
    }

    @Test
    fun eventStateStreamingForwardsWithoutRetainingFullText() {
        val forwarded = StringBuilder()
        val state = EventState(collectContent = false, onText = { forwarded.append(it) })
        repeat(500) { state.apply(jobj("type" to jstr("TEXT_MESSAGE_CONTENT"), "delta" to jstr("ab"))) }
        assertEquals(1000, forwarded.length)
        assertEquals("", state.text)
    }


    @Test
    fun conversationAnchorIgnoresDynamicSystemPrompt() {
        fun messages(system: String) = listOf(
            jobj("role" to jstr("system"), "content" to jstr(system)),
            jobj("role" to jstr("user"), "content" to jstr("第一问")),
        )
        assertEquals(conversationAnchorOf(messages("时间 08:00")), conversationAnchorOf(messages("时间 08:01")))
        val other = listOf(jobj("role" to jstr("user"), "content" to jstr("另一个新对话")))
        assertFalse(conversationAnchorOf(messages("任意系统提示")) == conversationAnchorOf(other))
    }

    @Test
    fun explicitConversationReusesThreadWhenHistoryAnchorChanges() {
        val registry = ConversationRegistry()
        val first = registry.resolve("uid-1", "tool-chat-7", "old-anchor", true, true, false)
        assertEquals("", first.threadId)
        registry.remember(first.key, first.anchor, "thread-abc")
        val second = registry.resolve("uid-1", "tool-chat-7", "changed-anchor", true, true, false)
        assertEquals(first.key, second.key)
        assertEquals("thread-abc", second.threadId)
        assertTrue(second.reused)
    }

    @Test
    fun automaticConversationSeparatesAccountsAndFirstQuestions() {
        val registry = ConversationRegistry()
        val first = registry.resolve("uid-1", "", "anchor-a", true, true, false)
        registry.remember(first.key, first.anchor, "thread-a")
        assertEquals("thread-a", registry.resolve("uid-1", "", "anchor-a", true, true, false).threadId)
        assertEquals("", registry.resolve("uid-1", "", "anchor-b", true, true, false).threadId)
        assertEquals("", registry.resolve("uid-2", "", "anchor-a", true, true, false).threadId)
    }

    @Test
    fun consecutiveSingleMessagesContinueOneConversation() {
        // 真机复现：自测面板先发「你好」，再发「你能做什么」，两次都只有一条用户消息、没有会话 ID。
        val registry = ConversationRegistry()
        val helloAnchor = conversationAnchorOf(listOf(jobj("role" to jstr("user"), "content" to jstr("你好"))))
        val hello = registry.resolve("uid-1", "", helloAnchor, false, true, false)
        assertEquals("", hello.threadId)
        registry.remember(hello.key, hello.anchor, "thread-hello")
        val followAnchor = conversationAnchorOf(listOf(jobj("role" to jstr("user"), "content" to jstr("你能做什么"))))
        val followUp = registry.resolve("uid-1", "", followAnchor, false, true, false)
        assertEquals("thread-hello", followUp.threadId)
        assertTrue(followUp.reused)
    }

    @Test
    fun newConversationStartsFreshThenContinues() {
        val registry = ConversationRegistry()
        val first = registry.resolve("uid-1", "", "a", false, true, false)
        registry.remember(first.key, first.anchor, "thread-1")
        val fresh = registry.resolve("uid-1", "", "b", false, true, true)
        assertEquals("", fresh.threadId)
        assertFalse(fresh.reused)
        registry.remember(fresh.key, fresh.anchor, "thread-2")
        val next = registry.resolve("uid-1", "", "c", false, true, false)
        assertEquals(fresh.key, next.key)
        assertEquals("thread-2", next.threadId)
        assertEquals("", registry.resolve("uid-1", "", "d", false, false, false).threadId)
    }

    @Test
    fun historyRequestAdoptsIntoDefaultContinuation() {
        val registry = ConversationRegistry()
        val chat = registry.resolve("uid-1", "", "first-question", true, true, false)
        registry.remember(chat.key, chat.anchor, "thread-chat")
        val single = registry.resolve("uid-1", "", "next-question", false, true, false)
        assertEquals("thread-chat", single.threadId)
        assertTrue(single.reused)
    }

}
