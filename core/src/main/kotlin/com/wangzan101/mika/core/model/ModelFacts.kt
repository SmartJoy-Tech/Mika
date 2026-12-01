package com.wangzan101.mika.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 内置的模型资料(models.dev 生成,见 tools/models/refresh-catalog.py),按预设服务商的地址分。
 * 只补服务商自己的模型列表没给的字段:上下文、看图、工具调用、思考;列表给了的照用列表的。
 * 认不出地址或模型时原样返回。
 */
object ModelFacts {
    private data class Fact(val context: Int?, val vision: Boolean?, val tools: Boolean?, val reasoning: Boolean?)

    private val byProvider: Map<String, Map<String, Fact>> by lazy {
        val text = ModelFacts::class.java.getResourceAsStream("/models/catalog.json")?.use { it.readBytes().decodeToString() }
            ?: return@lazy emptyMap()
        val providers = Json.parseToJsonElement(text).jsonObject["providers"]?.jsonObject ?: return@lazy emptyMap()
        providers.mapKeys { normalize(it.key) }.mapValues { (_, models) ->
            models.jsonObject.mapValues { (_, f) ->
                val o = f as JsonObject
                Fact(o["c"]?.jsonPrimitive?.intOrNull, o["v"]?.jsonPrimitive?.booleanOrNull,
                    o["t"]?.jsonPrimitive?.booleanOrNull, o["r"]?.jsonPrimitive?.booleanOrNull)
            }
        }
    }

    private fun normalize(url: String) = url.trim().trimEnd('/').lowercase()

    /** 服务商列表里的模型名可能带厂商前缀(openai/gpt-x);先按原名找,再按去掉前缀的找。 */
    private fun lookup(baseUrl: String, id: String): Fact? {
        val models = byProvider[normalize(baseUrl)] ?: return null
        val key = id.lowercase()
        return models[key] ?: models[key.substringAfterLast('/')]
    }

    fun fill(baseUrl: String, m: ListedModel): ListedModel {
        val f = lookup(baseUrl, m.id) ?: return m
        return m.copy(
            contextTokens = m.contextTokens ?: f.context,
            vision = m.vision ?: f.vision,
            toolCalls = m.toolCalls ?: f.tools,
            reasoning = m.reasoning ?: f.reasoning,
        )
    }
}
