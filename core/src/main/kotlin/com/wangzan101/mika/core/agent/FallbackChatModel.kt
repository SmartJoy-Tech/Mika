package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StreamingChatModel
import com.wangzan101.mika.core.model.ToolSpec
import kotlinx.coroutines.CancellationException

/**
 * 按顺序排好的一串模型(主的在前,后面是备援),遇到可转移的错误换下一个。给前台(聊天和通话)用:
 * 它们不经过 [ModelCaller],也不像 [GroupPool] 那样有模型组和健康记录,只要一条有序的备援链。
 *
 * 换模型的语义和 [GroupPool] 的旁路转移一致:换到第二个起去掉别家模型的思考内容和工具调用私有字段
 * ([stripForeignPrivate]),流式里已经吐过字就先用 onText("") 清空再看下一个。
 */
class FallbackChatModel(
    private val models: List<ChatModel>,
) : StreamingChatModel {
    init {
        require(models.isNotEmpty()) { "FallbackChatModel requires at least one model" }
    }

    override val capabilities: Capabilities
        get() = models.first().capabilities

    override val name: String
        get() = models.first().name

    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
        attempt(system, messages, tools, onText = null)

    override suspend fun completeStreaming(
        system: String,
        messages: List<Message>,
        tools: List<ToolSpec>,
        onText: (String) -> Unit,
    ): ModelReply = attempt(system, messages, tools, onText)

    private suspend fun attempt(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: ((String) -> Unit)?): ModelReply {
        var last: Throwable? = null
        for ((index, model) in models.withIndex()) {
            // 主模型看原样的上文;换到备援时它读不懂别家的私有字段,原样发过去常被直接拒绝
            val view = if (index == 0) messages else stripForeignPrivate(messages)
            try {
                return if (onText != null && model is StreamingChatModel) {
                    model.completeStreaming(system, view, tools, onText)
                } else {
                    model.complete(system, view, tools).also { r ->
                        if (onText != null) {
                            r.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
                                .takeIf { it.isNotEmpty() }?.let(onText)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
                onText?.invoke("")
                if (index == models.lastIndex || !canFailover(e)) throw e
            }
        }
        throw last ?: IllegalStateException("FallbackChatModel has no models")
    }

    private fun canFailover(e: Throwable): Boolean =
        FailoverPolicy.canFailover(e) ||
            e is ModelError.GroupExhausted ||
            e is ModelError.GroupUnavailable
}
