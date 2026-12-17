package com.wangzan101.mika.core.cap.slack

import com.wangzan101.mika.core.run.ChannelMarkup
import com.wangzan101.mika.core.run.ChannelText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException

@Serializable
data class SlackBotIdentity(
    val url: String = "",
    val team: String = "",
    val user: String = "",
    @SerialName("team_id") val teamId: String = "",
    @SerialName("user_id") val userId: String = "",
    @SerialName("bot_id") val botId: String? = null,
)

@Serializable
data class SlackFile(
    val id: String = "",
    val name: String = "image.png",
    val mimetype: String = "",
    val size: Long = 0L,
    @SerialName("url_private_download") val urlPrivateDownload: String? = null,
    @SerialName("url_private") val urlPrivate: String? = null,
) {
    fun isImage(): Boolean {
        val ct = mimetype.lowercase()
        if (ct.startsWith("image/")) return true
        val lower = name.lowercase()
        return lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
            lower.endsWith(".webp") || lower.endsWith(".gif")
    }
}

@Serializable
data class SlackMessage(
    val eventId: String,
    val channelId: String,
    val channelType: String,
    val userId: String,
    val teamId: String = "",
    val text: String = "",
    val ts: String = "",
    val threadTs: String? = null,
    val files: List<SlackFile> = emptyList(),
)

/** 频道里 @机器人 的事件类型;转成的 [SlackMessage.channelType] 也记成它,和私信("im")分开。 */
const val SLACK_MENTION = "app_mention"

/**
 * 私信里的一条消息(Socket 事件或 conversations.history 里的一项)转成 [SlackMessage]:
 * 只认普通消息和带文件的消息,机器人发的、编辑删除这类子类型都不要。两条来路同一套规则。
 */
internal fun slackImMessageOf(json: Json, event: JsonObject, channelId: String, eventId: String?, teamId: String): SlackMessage? =
    slackMessageOf(json, event, channelId, eventId, teamId)

/** [slackImMessageOf] 的规则,事件类型和记下的会话类型可换(频道里 @机器人 的事件见 [SLACK_MENTION])。 */
internal fun slackMessageOf(
    json: Json, event: JsonObject, channelId: String, eventId: String?, teamId: String,
    type: String = "message", channelType: String = "im",
): SlackMessage? {
    if (event["type"]?.jsonPrimitive?.contentOrNull != type) return null
    val subtype = event["subtype"]?.jsonPrimitive?.contentOrNull
    if (subtype != null && subtype != "file_share") return null
    if (event["bot_id"]?.jsonPrimitive?.contentOrNull != null) return null
    val userId = event["user"]?.jsonPrimitive?.contentOrNull ?: return null
    val ts = event["ts"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val files = (event["files"] as? JsonArray)?.mapNotNull {
        runCatching { json.decodeFromJsonElement(SlackFile.serializer(), it) }.getOrNull()
    }.orEmpty()
    return SlackMessage(
        eventId = eventId ?: event["client_msg_id"]?.jsonPrimitive?.contentOrNull ?: "$channelId:$ts",
        channelId = channelId,
        channelType = channelType,
        userId = userId,
        teamId = teamId,
        text = event["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        ts = ts,
        threadTs = event["thread_ts"]?.jsonPrimitive?.contentOrNull,
        files = files,
    )
}

/** Slack 的 ts("秒.微秒")按数值比先后。 */
fun slackTsAfter(ts: String, other: String): Boolean =
    (ts.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO) > (other.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO)

class SlackApiException(
    val errorCode: String,
    override val message: String,
) : IOException(message), com.wangzan101.mika.core.run.ChannelRejection

class SlackAuthException(
    val errorCode: String,
    message: String,
) : IOException(message), com.wangzan101.mika.core.run.ChannelRejection

class SlackSocketDisabledException(message: String) : IOException(message)

/** Slack Web API。[http] 由调用方按代理设置构造(见 SlackRuntime),这里不自己建客户端。 */
class SlackApi(
    private val http: OkHttpClient,
    private val baseUrl: String = DEFAULT_BASE_URL,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val formMedia = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()
    private val octetMedia = "application/octet-stream".toMediaType()

    suspend fun authTest(rawBotToken: String): SlackBotIdentity = withContext(Dispatchers.IO) {
        val token = sanitizeToken(rawBotToken)
        val raw = postJson("$baseUrl/auth.test", token, "{}")
        json.decodeFromString(SlackBotIdentity.serializer(), raw)
    }

    suspend fun openSocketConnection(rawAppToken: String): String = withContext(Dispatchers.IO) {
        val token = sanitizeToken(rawAppToken)
        val raw = postJson("$baseUrl/apps.connections.open", token, "{}")
        val obj = json.parseToJsonElement(raw) as JsonObject
        obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw IOException("Slack apps.connections.open returned no WebSocket URL")
    }

    suspend fun postMessage(
        rawBotToken: String,
        channelId: String,
        text: String,
        threadTs: String? = null,
    ): String? = withContext(Dispatchers.IO) {
        val token = sanitizeToken(rawBotToken)
        val chunks = ChannelText.prepare(text, ChannelMarkup.SlackMrkdwn, MAX_MESSAGE_CHARS).ifEmpty { listOf(" ") }
        var firstTs: String? = null
        chunks.forEachIndexed { idx, chunk ->
            val payload = buildJsonObject {
                put("channel", channelId)
                put("text", chunk)
                // 切成几条时每条都挂进同一个消息列,不让后面几条落到频道顶层
                if (!threadTs.isNullOrBlank()) {
                    put("thread_ts", threadTs)
                }
            }.toString()
            val raw = postJson("$baseUrl/chat.postMessage", token, payload)
            if (idx == 0) {
                firstTs = runCatching {
                    (json.parseToJsonElement(raw) as? JsonObject)?.get("ts")?.jsonPrimitive?.contentOrNull
                        ?.takeIf { it.isNotBlank() }
                }.getOrNull()
            }
        }
        firstTs
    }

    /**
     * 私信 [channelId] 里 [oldestTs] 之后的消息(不含它),按时间从旧到新。离线期间漏掉的消息靠它补。
     * 接口一次最多给 [limit] 条、从新到旧;还有更多(`has_more`)时把这一页最旧那条的 ts 当 `latest` 接着往前翻
     * (时间边界不含那条自己),翻到没有更多为止。先取完再按从旧到新交给调用方,任务照用户发的先后起。
     */
    suspend fun historyAfter(rawBotToken: String, channelId: String, oldestTs: String, limit: Int = 100): List<SlackMessage> =
        withContext(Dispatchers.IO) {
            val token = sanitizeToken(rawBotToken)
            val collected = mutableListOf<SlackMessage>()
            var latest: String? = null
            while (true) {
                val body = json.parseToJsonElement(
                    executeSlackCall(
                        Request.Builder()
                            .url(buildString {
                                append("$baseUrl/conversations.history?channel=${urlEncode(channelId)}&oldest=${urlEncode(oldestTs)}&limit=$limit")
                                latest?.let { append("&latest=${urlEncode(it)}") }
                            })
                            .header("Authorization", "Bearer $token")
                            .get()
                            .build(),
                    ),
                ) as? JsonObject ?: break
                val messages = body["messages"] as? JsonArray
                if (messages != null) {
                    collected += messages.mapNotNull { (it as? JsonObject)?.let { e -> slackImMessageOf(json, e, channelId, eventId = null, teamId = "") } }
                }
                // 没有更多、或者这一页没有能当边界的 ts,就到此为止
                val oldest = messages?.mapNotNull { (it as? JsonObject)?.get("ts")?.jsonPrimitive?.contentOrNull }
                    ?.minWithOrNull(compareBy<String> { it.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO })
                if (body["has_more"]?.jsonPrimitive?.booleanOrNull != true || oldest == null) break
                val previous = latest
                latest = oldest
                // 边界得往前走;没往前走就停,别让循环停不下来
                if (previous != null && !slackTsAfter(previous, oldest)) break
            }
            collected.filter { slackTsAfter(it.ts, oldestTs) }.sortedBy { it.ts.toBigDecimalOrNull() }
        }

    suspend fun deleteMessage(rawBotToken: String, channelId: String, ts: String): Unit = withContext(Dispatchers.IO) {
        val token = sanitizeToken(rawBotToken)
        val payload = buildJsonObject {
            put("channel", channelId)
            put("ts", ts)
        }.toString()
        postJson("$baseUrl/chat.delete", token, payload)
    }

    suspend fun uploadImage(
        rawBotToken: String,
        channelId: String,
        bytes: ByteArray,
        fileName: String,
        caption: String = "",
        /** 有值时发到这个消息列里(和文字的 thread_ts 同一个值)。 */
        threadTs: String? = null,
    ) = withContext(Dispatchers.IO) {
        val token = sanitizeToken(rawBotToken)
        val safeName = fileName.ifBlank { "image.jpg" }
        val formBody = "filename=${urlEncode(safeName)}&length=${bytes.size}"
        val req1 = Request.Builder()
            .url("$baseUrl/files.getUploadURLExternal")
            .header("Authorization", "Bearer $token")
            .post(formBody.toRequestBody(formMedia))
            .build()
        val res1 = json.parseToJsonElement(executeSlackCall(req1)) as JsonObject
        val uploadUrl = res1["upload_url"]?.jsonPrimitive?.contentOrNull
            ?: throw IOException("Missing upload_url from Slack")
        val fileId = res1["file_id"]?.jsonPrimitive?.contentOrNull
            ?: throw IOException("Missing file_id from Slack")

        val req2 = Request.Builder()
            .url(uploadUrl)
            .post(bytes.toRequestBody(octetMedia))
            .build()
        http.newCall(req2).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Slack binary upload failed (${r.code})")
        }

        val completePayload = buildJsonObject {
            put("files", buildJsonArray {
                add(buildJsonObject {
                    put("id", fileId)
                    put("title", safeName)
                })
            })
            put("channel_id", channelId)
            if (!threadTs.isNullOrBlank()) put("thread_ts", threadTs)
            if (caption.isNotBlank()) put("initial_comment", ChannelText.format(caption, ChannelMarkup.SlackMrkdwn).take(MAX_MESSAGE_CHARS))
        }.toString()
        postJson("$baseUrl/files.completeUploadExternal", token, completePayload)
    }

    suspend fun downloadPrivateFile(
        rawBotToken: String,
        url: String,
        maxBytes: Long = MAX_DOWNLOAD_BYTES,
    ): ByteArray = withContext(Dispatchers.IO) {
        val token = sanitizeToken(rawBotToken)
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IOException("Slack file download failed (${res.code})")
            val body = res.body ?: throw IOException("Empty Slack file body")
            val len = body.contentLength()
            if (len > maxBytes) throw IOException("Slack file exceeds limit ($len > $maxBytes)")
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            body.byteStream().use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > maxBytes) throw IOException("Slack file exceeds limit ($total > $maxBytes)")
                    out.write(buf, 0, n)
                }
            }
            out.toByteArray()
        }
    }

    private suspend fun postJson(url: String, token: String, payload: String): String {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .post(payload.toRequestBody(jsonMedia))
            .build()
        return executeSlackCall(req)
    }

    private suspend fun executeSlackCall(req: Request): String {
        for (attempt in 0..1) {
            try {
                http.newCall(req).execute().use { res ->
                    if (res.code == 429 && attempt == 0) {
                        val waitSec = res.header("Retry-After")?.toLongOrNull()?.coerceIn(1L, 15L) ?: 2L
                        delay(waitSec * 1000L)
                        return@use
                    }
                    if (res.code == 401) throw SlackAuthException("invalid_auth", "Slack HTTP 401")
                    val raw = res.body?.string().orEmpty()
                    if (!res.isSuccessful) throw IOException("Slack HTTP ${res.code}: ${raw.take(200)}")
                    val obj = json.parseToJsonElement(raw) as? JsonObject
                        ?: throw IOException("Invalid Slack JSON response")
                    val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull == true
                    if (!ok) {
                        val err = obj["error"]?.jsonPrimitive?.contentOrNull ?: "unknown_error"
                        if (err in AUTH_ERRORS) throw SlackAuthException(err, "Slack auth error: $err")
                        throw SlackApiException(err, "Slack API error: $err")
                    }
                    return raw
                }
            } catch (e: CancellationException) {
                throw e
            }
        }
        throw IOException("Slack request exhausted retries")
    }

    private fun urlEncode(value: String): String =
        java.net.URLEncoder.encode(value, Charsets.UTF_8.name())

    companion object {
        const val DEFAULT_BASE_URL = "https://slack.com/api"
        const val APPS_PORTAL_URL = "https://api.slack.com/apps"
        const val MAX_MESSAGE_CHARS = 3900
        const val MAX_DOWNLOAD_BYTES = 20L * 1024L * 1024L
        /** token 被拒、被撤销、过期,或账号/工作区被停用:重试不会好,要重新绑定。 */
        val AUTH_ERRORS = setOf(
            "invalid_auth", "not_authed", "token_revoked", "token_expired", "account_inactive",
            "team_disabled",
        )

        fun sanitizeToken(raw: String): String {
            val trimmed = raw.trim().trim('"', '\'')
            return if (trimmed.startsWith("Bearer ", ignoreCase = true)) trimmed.substring(7).trim() else trimmed
        }

        fun isValidBotTokenFormat(raw: String): Boolean {
            val clean = sanitizeToken(raw)
            return clean.startsWith("xoxb-") && clean.length >= 20 && clean.none { it.isWhitespace() }
        }

        fun isValidAppTokenFormat(raw: String): Boolean {
            val clean = sanitizeToken(raw)
            return clean.startsWith("xapp-") && clean.length >= 20 && clean.none { it.isWhitespace() }
        }

        fun dmDeepLink(teamId: String, botUserId: String): String =
            if (teamId.isNotBlank()) "https://slack.com/app_redirect?channel=${botUserId.trim()}&team=${teamId.trim()}"
            else "https://slack.com/app_redirect?channel=${botUserId.trim()}"

        fun appManifestJson(): String = """
            {
              "display_information": {
                "name": "Mika"
              },
              "features": {
                "app_home": {
                  "home_tab_enabled": false,
                  "messages_tab_enabled": true,
                  "messages_tab_read_only_enabled": false
                },
                "bot_user": {
                  "display_name": "Mika",
                  "always_online": true
                }
              },
              "oauth_config": {
                "scopes": {
                  "bot": [
                    "app_mentions:read",
                    "chat:write",
                    "im:history",
                    "files:read",
                    "files:write"
                  ]
                }
              },
              "settings": {
                "event_subscriptions": {
                  "bot_events": [
                    "app_mention",
                    "message.im"
                  ]
                },
                "interactivity": {
                  "is_enabled": false
                },
                "org_deploy_enabled": false,
                "socket_mode_enabled": true,
                "token_rotation_enabled": false
              }
            }
        """.trimIndent()
    }
}
