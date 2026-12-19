package com.tdocs.gateway.http

import com.tdocs.gateway.core.Engine
import com.tdocs.gateway.core.JsonParser
import com.tdocs.gateway.core.J
import com.tdocs.gateway.core.ModelCatalog
import com.tdocs.gateway.core.Outcome
import com.tdocs.gateway.core.Tdocs
import com.tdocs.gateway.core.bool
import com.tdocs.gateway.core.field
import com.tdocs.gateway.core.jnum
import com.tdocs.gateway.core.jobj
import com.tdocs.gateway.core.jstr
import com.tdocs.gateway.core.openAiErrorBody
import com.tdocs.gateway.core.str
import java.security.MessageDigest

class GatewayHttp(
    private val engineProvider: () -> Engine?,
    private val apiKeyProvider: () -> String,
    private val version: String,
    private val startedAt: Long,
    private val portProvider: () -> Int,
    private val lanProvider: () -> Boolean,
) {
    fun handle(request: HttpRequest): Outcome {
        if (request.method == "OPTIONS") {
            return Outcome(204, "text/plain; charset=utf-8", body = ByteArray(0))
        }
        val path = request.path.trimEnd('/').ifEmpty { "/" }
        if (path == "/" && request.method == "GET") {
            return landing()
        }
        if (path == "/healthz" && request.method == "GET") {
            return health()
        }
        if (!path.startsWith("/v1/") && path != "/chat/completions" && path != "/models") {
            return errorOutcome(404, "未知路径（本地策略）：$path")
        }
        if (!authorized(request)) {
            return errorOutcome(401, "API Key 无效（本地策略）")
        }
        val engine = engineProvider() ?: return errorOutcome(503, "网关未运行（本地策略）")

        val normalized = when (path) {
            "/models" -> "/v1/models"
            "/chat/completions" -> "/v1/chat/completions"
            else -> path
        }
        if (normalized == "/v1/models") {
            if (request.method != "GET") return errorOutcome(405, "只支持 GET（本地策略）")
            return engine.models()
        }
        if (normalized.startsWith("/v1/models/")) {
            if (request.method != "GET") return errorOutcome(405, "只支持 GET（本地策略）")
            val id = normalized.removePrefix("/v1/models/")
            val model = ModelCatalog.find(id) ?: return errorOutcome(404, "模型不存在（本地策略）：$id")
            val body = jobj(
                "id" to jstr(model.id),
                "object" to jstr("model"),
                "created" to jnum(System.currentTimeMillis() / 1000),
                "owned_by" to jstr("tdocs"),
            )
            return Outcome(200, "application/json; charset=utf-8", body = body.toJson().toByteArray(Charsets.UTF_8))
        }
        if (normalized == "/v1/chat/completions") {
            if (request.method != "POST") return errorOutcome(405, "只支持 POST（本地策略）")
            val payload = if (request.body.isEmpty()) null else JsonParser.parseOrNull(String(request.body, Charsets.UTF_8))
            if (payload !is J.Obj) return errorOutcome(400, "请求体不是 JSON（本地策略）")
            val session = request.headers["x-tdocs-session"].orEmpty()
                .ifEmpty { request.headers["x-session-id"].orEmpty() }
                .ifEmpty { request.headers["x-conversation-id"].orEmpty() }
                .ifEmpty { payload.str("conversation_id") }
                .ifEmpty { payload.str("session_id") }
                .ifEmpty { payload.str("chat_id") }
            val forcedNew = request.headers["x-new-conversation"].asFlag() ||
                payload.bool("new_conversation") ||
                session.trim().lowercase() in setOf("new", "new-conversation", "新对话", "新会话")
            val accountHint = request.headers["x-tdocs-account"].orEmpty()
                .ifEmpty { payload.str("account") }
                .ifEmpty { payload.str("account_id") }
            return try {
                engine.chat(payload, session, newConversation = forcedNew, accountHint = accountHint)
            } catch (error: Exception) {
                errorOutcome(500, "网关内部错误：${error.message ?: error.javaClass.simpleName}")
            }
        }
        return errorOutcome(404, "未知路径（本地策略）：$path")
    }

    private fun String?.asFlag(): Boolean {
        val value = this?.trim()?.lowercase() ?: return false
        return value == "1" || value == "true" || value == "yes" || value == "on"
    }

    private fun authorized(request: HttpRequest): Boolean {
        val expected = apiKeyProvider().trim()
        if (expected.isEmpty()) return true
        val candidates = ArrayList<String>()
        request.headers["authorization"]?.let { raw ->
            val trimmed = raw.trim()
            candidates.add(trimmed)
            if (trimmed.lowercase().startsWith("bearer ")) candidates.add(trimmed.substring(7).trim())
        }
        request.headers["x-api-key"]?.let { candidates.add(it.trim()) }
        request.headers["x-goog-api-key"]?.let { candidates.add(it.trim()) }
        request.query["key"]?.let { candidates.add(it.trim()) }
        request.query["api_key"]?.let { candidates.add(it.trim()) }
        for (candidate in candidates) {
            if (candidate.isNotEmpty() && MessageDigest.isEqual(
                    candidate.toByteArray(Charsets.UTF_8),
                    expected.toByteArray(Charsets.UTF_8),
                )
            ) {
                return true
            }
        }
        return false
    }

    private fun health(): Outcome {
        val engine = engineProvider()
        val payload = jobj(
            "status" to jstr(if (engine != null) "ok" else "stopped"),
            "service" to jstr("docs-gateway"),
            "version" to jstr(version),
            "provider" to jstr("tdocs"),
            "uptime_seconds" to jnum((System.currentTimeMillis() - startedAt) / 1000),
            "models" to jnum(ModelCatalog.models.size),
        )
        return Outcome(200, "application/json; charset=utf-8", body = payload.toJson().toByteArray(Charsets.UTF_8))
    }

    private fun landing(): Outcome {
        val port = portProvider()
        val host = if (lanProvider()) "0.0.0.0" else "127.0.0.1"
        val html = """
            <!doctype html>
            <html lang="zh-CN"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>文档网关</title>
            <style>
            :root{color-scheme:dark}
            body{margin:0;background:#0b0e14;color:#e8edf7;font:16px/1.6 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,"Helvetica Neue",Arial,"PingFang SC","Microsoft YaHei",sans-serif;display:flex;min-height:100vh;align-items:center;justify-content:center}
            .card{width:min(560px,90vw);background:linear-gradient(160deg,#141b2b,#0f141f);border:1px solid #253249;border-radius:22px;padding:34px 32px;box-shadow:0 24px 60px rgba(0,0,0,.45)}
            .kicker{font-size:12px;letter-spacing:.18em;color:#7f93b8;text-transform:uppercase}
            h1{margin:8px 0 4px;font-size:28px;letter-spacing:-.02em}
            .sub{color:#93a4c3;margin-bottom:24px}
            .row{display:flex;justify-content:space-between;padding:12px 0;border-top:1px solid #1c2639;font-size:14px}
            .k{color:#7f93b8}.v{color:#dbe6fb;font-family:ui-monospace,SFMono-Regular,Menlo,monospace}
            .ok{color:#5ad19a}.bad{color:#ff8a8a}
            .hint{margin-top:22px;font-size:12px;color:#64769a;line-height:1.8}
            </style></head><body><div class="card">
            <div class="kicker">OpenAI Compatible Gateway</div>
            <h1>文档网关</h1>
            <div class="sub">腾讯文档 AI · 本地反向代理</div>
            <div class="row"><span class="k">服务状态</span><span class="v ${if (engineProvider() != null) "ok" else "bad"}">${if (engineProvider() != null) "运行中" else "已停止"}</span></div>
            <div class="row"><span class="k">监听地址</span><span class="v">$host:$port</span></div>
            <div class="row"><span class="k">Chat 接口</span><span class="v">POST /v1/chat/completions</span></div>
            <div class="row"><span class="k">模型接口</span><span class="v">GET /v1/models</span></div>
            <div class="row"><span class="k">健康检查</span><span class="v">GET /healthz</span></div>
            <div class="hint">在客户端把 Base URL 填为 http://$host:$port/v1，API Key 使用应用「设置」里显示的密钥。</div>
            </div></body></html>
        """.trimIndent()
        return Outcome(200, "text/html; charset=utf-8", body = html.toByteArray(Charsets.UTF_8))
    }

    private fun errorOutcome(status: Int, message: String): Outcome = Outcome(
        status = status,
        contentType = "application/json; charset=utf-8",
        body = openAiErrorBody(message, status).toByteArray(Charsets.UTF_8),
    )
}
