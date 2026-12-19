package com.tdocs.gateway.core

data class ProviderModel(
    val id: String,
    val displayName: String,
    val contextLimit: Int,
    val outputLimit: Int,
    val reasoning: Boolean,
    val image: Boolean,
    val toolcall: Boolean,
)

object ModelCatalog {
    const val DEFAULT_MODEL = "hy4-flash-free"
    const val DEEPSEEK_FLASH = "deepseek-v4.1-flash"
    const val DEEPSEEK_PRO = "deepseek-v4-pro"
    const val AUTO_UPSTREAM = "auto"

    val models: List<ProviderModel> = listOf(
        ProviderModel(DEFAULT_MODEL, DEFAULT_MODEL, 1_000_000, 40_000, true, true, true),
        ProviderModel(DEEPSEEK_FLASH, "Deepseek-V4.1-Flash", 1_000_000, 40_000, true, true, true),
        ProviderModel(DEEPSEEK_PRO, DEEPSEEK_PRO, 300_000, 40_000, false, false, false),
    )

    fun find(id: String?): ProviderModel? {
        val normalized = normalize(id)
        return models.firstOrNull { it.id == normalized }
    }

    /** 客户端可能传 "provider/model" 形式，取最后一段。 */
    fun normalize(id: String?): String {
        val raw = (id ?: "").trim()
        val cut = raw.lastIndexOf('/')
        return if (cut >= 0) raw.substring(cut + 1) else raw
    }

    /** 上游 model 字段：hy4 走 auto；两个 deepseek 用固定 id；未知模型不附加字段。 */
    fun upstreamModelId(id: String?): String {
        return when (normalize(id)) {
            DEEPSEEK_FLASH -> DEEPSEEK_FLASH
            DEEPSEEK_PRO -> DEEPSEEK_PRO
            DEFAULT_MODEL -> AUTO_UPSTREAM
            else -> ""
        }
    }

    fun openAiList(created: Long): J {
        val data = ArrayList<J>()
        for (model in models) {
            data.add(
                jobj(
                    "id" to jstr(model.id),
                    "object" to jstr("model"),
                    "created" to jnum(created),
                    "owned_by" to jstr("tdocs"),
                    "context_length" to jnum(model.contextLimit),
                    "max_output_tokens" to jnum(model.outputLimit),
                ),
            )
        }
        return jobj(
            "object" to jstr("list"),
            "data" to J.Arr(data),
        )
    }
}
