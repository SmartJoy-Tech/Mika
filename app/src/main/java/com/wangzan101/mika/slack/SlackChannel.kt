package com.wangzan101.mika.slack

import com.wangzan101.mika.diag.MikaLog
import com.wangzan101.mika.channel.ChannelGroupMentions
import com.wangzan101.mika.channel.ChannelInbox
import com.wangzan101.mika.channel.ChannelPlaceholders
import com.wangzan101.mika.channel.PendingChannelMessage
import com.wangzan101.mika.core.agent.AttachmentLines
import com.wangzan101.mika.core.cap.slack.SLACK_MENTION
import com.wangzan101.mika.core.cap.slack.SlackApi
import com.wangzan101.mika.core.cap.slack.SlackMessage
import com.wangzan101.mika.core.run.ChannelPairing
import com.wangzan101.mika.core.run.Channel
import com.wangzan101.mika.core.run.ChannelInputSink
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.SendOutcome
import com.wangzan101.mika.core.run.sendOutcomeOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Slack 渠道:私信只收主人在和应用的私信里发的消息;频道里只收 @Mika 的消息(app_mention),而且要群聊开关让收
 * ([SlackStore.groups])。收件规则(提问编号、停止、图片收不下来)走共用的 [ChannelInbox],和微信、Telegram、Discord 一致。
 */
class SlackChannel(
    private val api: SlackApi,
    private val store: SlackStore,
    private val images: SlackImages,
    private val imageDownloadLimit: () -> Long,
    private val imageFailureText: () -> String,
    activeAsk: (String) -> Delivery.Ask? = { null },
    reportImageFailure: (suspend (ChannelPeer, Delivery.Notice) -> Unit)? = null,
) : Channel {

    override val id: String = ID
    override val supportsImages: Boolean = true
    override val confirms: Boolean = false
    @Volatile private var sink: ChannelInputSink? = null
    private val inboxLock = Mutex()
    private val placeholders = ChannelPlaceholders<String>()
    private val inbox = ChannelInbox(ID, activeAsk) { peer, notice ->
        reportImageFailure?.invoke(peer, notice) ?: send(peer, notice)
    }

    override fun isAlive(peer: ChannelPeer): Boolean = store.accepts(peer)

    override fun start(sink: ChannelInputSink): AutoCloseable {
        this.sink = sink
        return AutoCloseable { if (this.sink === sink) this.sink = null }
    }

    override fun acknowledge(messageId: String) = store.acknowledge(messageId)

    override suspend fun send(peer: ChannelPeer, delivery: Delivery): SendOutcome {
        if (!store.accepts(peer)) return SendOutcome.Failed
        val account = store.current() ?: return SendOutcome.Failed

        return withContext(Dispatchers.IO) {
            try {
                val threadTs = peer.replyReference ?: store.lastThread(peer)
                when (delivery) {
                    is Delivery.Image -> {
                        if (!images.verify(peer, delivery)) {
                            MikaLog.w(TAG, "Skipping unverified outbound Slack image: ${delivery.uri}")
                            return@withContext SendOutcome.Failed
                        }
                        // 本地读图出错:肯定没发出去
                        val bytes = try { images.read(peer, delivery) } catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            MikaLog.w(TAG, "Failed to read outbound Slack image", e)
                            return@withContext SendOutcome.Failed
                        }
                        val fileName = delivery.name.ifBlank { delivery.uri.substringAfterLast('/') }.ifBlank { "image.jpg" }
                        // 和文字落在同一处:频道里那一轮的图片也挂进消息列
                        api.uploadImage(account.botToken, targetOf(peer), bytes, fileName, threadTs = threadTs)
                    }

                    is Delivery.Result -> sendText(account, peer, delivery.text, threadTs)
                    is Delivery.Ask -> sendText(account, peer, delivery.text, threadTs)
                    is Delivery.Progress -> sendText(account, peer, delivery.text, threadTs)
                    is Delivery.Notice -> placeholders.sent(delivery, sendText(account, peer, delivery.text, threadTs))
                }
                placeholders.retire(delivery) { api.deleteMessage(account.botToken, targetOf(peer), it) }
                SendOutcome.Delivered
            } catch (e: Exception) {
                sendOutcomeOf(e).also { MikaLog.w(TAG, "Slack delivery send $it", e) }
            }
        }
    }

    private suspend fun sendText(account: SlackAccount, peer: ChannelPeer, text: String, threadTs: String?): String? {
        val body = text.trim()
        if (body.isEmpty()) return null
        return api.postMessage(account.botToken, targetOf(peer), body, threadTs)
    }

    /** 发到哪个 Slack 会话:群里那一轮回到那个频道(挂在 @Mika 那条消息的消息列里),私聊回到私信。 */
    private fun targetOf(peer: ChannelPeer): String = peer.group ?: peer.threadId

    /**
     * 这条消息是谁、在哪说的,以及要办的事(频道里去掉 @Mika 之后的那段)。私信要是主人的;
     * 频道里要 @ 到 Mika、开关让收,还得带了点东西(只 @ 一下不算)。都不是时为 null,这条什么也不做。
     */
    private fun addressed(message: SlackMessage, account: SlackAccount): Pair<ChannelPeer, String>? = when (message.channelType) {
        "im" -> ChannelPeer(ID, message.userId, message.channelId) to message.text.trim()
        SLACK_MENTION -> ChannelGroupMentions.extractUserIdMention(message.text, account.botUserId)
            ?.takeUnless { ChannelGroupMentions.isBareMention(it, hasAttachments = message.files.isNotEmpty(), quotesMessage = false) }
            ?.let { body ->
                val reply = message.threadTs?.takeIf { it.isNotBlank() } ?: message.ts.takeIf { it.isNotBlank() }
                store.groups.peer(ID, message.userId, message.channelId)?.copy(replyReference = reply)?.let { it to body }
            }
        else -> null
    }

    /** 只验证和落盘，成功返回后 Socket 才确认。下载和投递留给收件协程。 */
    internal fun stageIncoming(message: SlackMessage, account: SlackAccount) {
        if (message.userId == account.botUserId) return
        val (peer, text) = addressed(message, account) ?: return
        if (store.current() != account || !store.accepts(peer)) return
        if (ChannelPairing.isPairingCommand(text)) return
        checkNotNull(sink) { "Slack inbox is not registered" }
        store.stage(SlackIncoming(message, inbox.inputAskId(peer.threadId)), peer, account)
    }

    /**
     * 重连后补收离线期间漏掉的主人消息:取上次收过的那条之后的私信历史,走和实时消息同一个入口
     * ([stageIncoming]),按 ts 去重。只有消息列外的消息(Slack 的历史接口不含列里的回复)。
     */
    internal suspend fun catchUp(account: SlackAccount, after: String? = store.catchUpCursor()) {
        if (after == null) return
        for (message in api.historyAfter(account.botToken, account.dmChannelId, after)) stageIncoming(message, account)
    }

    /** 连上后先重投未确认的消息，再处理还没下载附件的事件；网络切换时两个收件协程串行。 */
    internal suspend fun drainIncoming(account: SlackAccount, replayPending: Boolean = false) = inboxLock.withLock {
        val input = sink ?: return@withLock
        if (replayPending) {
            for (pending in store.pending()) {
                if (!current(account, input)) return@withLock
                if (store.accepts(pending.peer)) dispatch(pending, input)
                else store.acknowledge(pending.messageId)
            }
        }
        for (incoming in store.incoming()) {
            if (!current(account, input)) return@withLock
            finishIncoming(incoming, account, input)
        }
    }

    private suspend fun finishIncoming(incoming: SlackIncoming, account: SlackAccount, input: ChannelInputSink) {
        val message = incoming.message
        val (peer, text) = addressed(message, account)?.takeIf { store.accepts(it.first) } ?: run {
            store.discard(incoming, account)
            return
        }
        val askId = incoming.askId
        val hasImages = message.files.any { it.isImage() }
        // Slack 的事件不带被引用消息的文件,没有引用里的图可算
        val (unsupported, alsoNotice) = inbox.verdict(text, ownImages = hasImages, otherAttachments = message.files.any { !it.isImage() })
        val pending = if (unsupported) {
            PendingChannelMessage(message.eventId, peer, inbox.unsupportedText(), noticeOnly = true)
        } else if (!hasImages) {
            PendingChannelMessage(
                message.eventId, peer, text,
                // 在消息列里回复,相当于引用了那一列的消息
                replyToAskId = inbox.textReplyTo(askId, text, quotesMessage = message.threadTs != null),
                requireMatchingAsk = false,
            )
        } else {
            try {
                val saved = images.saveIncoming(account.botToken, message, peer, imageDownloadLimit())
                if (saved.isEmpty()) throw IOException("No Slack image could be saved")
                if (askId != null && inbox.inputAskId(peer.threadId) != askId) {
                    // 收图期间提问换了:这条不再是那个提问的回答,只确认收下
                    store.discard(incoming, account)
                    return
                }
                PendingChannelMessage(
                    message.eventId, peer, AttachmentLines.composeBytes(text, saved.map { it.workspacePath to it.bytes }),
                    replyToAskId = askId,
                    requireMatchingAsk = askId != null,
                    alsoNotice = alsoNotice,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                PendingChannelMessage(message.eventId, peer, imageFailureText(), noticeOnly = true)
            }
        }
        if (current(account, input) && store.prepare(incoming, pending, account)) {
            dispatch(pending, input)
        }
    }

    private fun current(account: SlackAccount, input: ChannelInputSink): Boolean =
        sink === input && store.current() == account

    private suspend fun dispatch(pending: PendingChannelMessage, input: ChannelInputSink) =
        inbox.dispatch(pending, input, acknowledge = { store.acknowledge(pending.messageId) })

    companion object {
        const val ID = "slack"
        private const val TAG = "SlackChannel"
    }
}
