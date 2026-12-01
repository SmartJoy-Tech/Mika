package com.wangzan101.mika.core.cap.phonedata

import com.wangzan101.mika.core.action.ActionRisk
import com.wangzan101.mika.core.action.Risk as ApprovalRisk
import com.wangzan101.mika.core.capability.Capability
import com.wangzan101.mika.core.capability.CapabilityKey
import com.wangzan101.mika.core.capability.CapabilityStatus
import com.wangzan101.mika.core.capability.PromptEnv
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.safety.gate.ConfirmationRequest
import com.wangzan101.mika.core.safety.gate.IrrevAction
import com.wangzan101.mika.core.tool.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

/**
 * 手机数据能力:直接读写短信、通话记录、联系人、日历、健康、媒体、剪贴板、系统设置、App 管理等,不经界面。
 * 权限由内置助手(shell 身份)替 Mika 一次授好,之后走标准接口;只有 shell 才有的(后台剪贴板、部分开关)每次经助手做。
 * 某项拿不到权限时如实报 permission_missing,原来经界面操作的路照样能用。
 */
const val PHONE_DATA = "phonedata"

/** 读哪类数据;App 侧按这些名字分发。 */
object PhoneDataKinds {
    val read = listOf(
        "sms", "sms_thread", "call_log", "contacts", "contact", "calendar", "health", "media",
        "clipboard", "device_status", "location", "app_usage", "apps", "system_setting", "notifications", "system_audio",
    )
    val write = listOf(
        "sms_insert", "sms_mark_read", "sms_delete", "call_log_delete", "contact_save", "contact_delete",
        "calendar_save", "calendar_delete", "health_write", "clipboard", "system_setting", "toggle", "app", "screen",
    )
    /** 删掉东西、卸载、清数据:改了收不回,每次先问用户。 */
    val irreversible = setOf("sms_delete", "call_log_delete", "contact_delete", "calendar_delete")
    val irreversibleAppOps = setOf("uninstall", "clear_data")
}

/**
 * App 侧实现。参数原样交给 App(工具已校验过 kind);结果是给模型的 JSON,失败时为
 * `{"ok":false,"error":码,"message":...}`。写入的结果带 before/after/changed/verified(写完读回核对)。
 */
interface PhoneDataPort {
    suspend fun read(kind: String, args: JsonObject): JsonObject
    suspend fun write(kind: String, args: JsonObject): JsonObject
    suspend fun sendSms(to: String, text: String, sim: String?): JsonObject
}

internal class PhoneDataCapability(val port: PhoneDataPort) : Capability {
    override val id = PHONE_DATA
    override val folds = true
    override fun status() = CapabilityStatus.Available
    override fun tools(): List<AgentTool> = PhoneDataGroup.tools
    override fun sections(env: PromptEnv): List<String> =
        if (env.isOpen(id) && tools().any { it.name in env.offered }) listOf(env.gate(Prompts.capability(PHONE_DATA))) else emptyList()
    override fun onTaskStart(ctx: ToolContext) { ctx[KEY] = this }
    companion object { val KEY = CapabilityKey<PhoneDataCapability>(PHONE_DATA) }
}

internal object PhoneDataGroup {
    val tools: List<AgentTool> = listOf(PhoneDataRead, PhoneDataWrite, SmsSend)
}

private fun anyObject(d: String) = buildJsonObject {
    put("type", "object"); put("description", d); put("additionalProperties", true)
}

private interface PhoneDataTool : AgentTool {
    override val capability get() = PHONE_DATA
    override val offScreen get() = true
    override fun available(ctx: ToolContext) = ctx[PhoneDataCapability.KEY] != null
}

private suspend fun guarded(block: suspend () -> JsonObject): ToolExecution = try {
    ToolExecution(block())
} catch (e: CancellationException) {
    throw e
} catch (e: SecurityException) {
    fail("permission_missing", e.message ?: "Android did not grant the permission for this data.")
} catch (e: Exception) {
    fail("phone_data_failed", e.message ?: e.javaClass.simpleName)
}

private val commonProps = mapOf(
    "query" to str("Text to match (sender, number, name, title, body, file name...)."),
    "id" to str("Item id from an earlier result (message, thread, contact, event, file...)."),
    "from" to str("Start of the time range: ISO date/time (2026-11-01 or 2026-11-01T08:00) or epoch milliseconds."),
    "to" to str("End of the time range, same forms as from."),
    "limit" to int("Maximum items, 1-500 (default 50).", 1, 500),
)

internal object PhoneDataRead : PhoneDataTool {
    override val verb = Verb.PhoneDataRead
    override val label = "读取手机数据"
    override val risk = Risk.Read
    override val entry = Entry.Opens
    override val def = ToolDef("phone_data_read", Prompts.tool("phone_data_read"), mapOf(
        "kind" to str("What to read.", PhoneDataKinds.read),
    ) + commonProps + mapOf(
        "type" to str("Sub-type: health record type (steps, heart_rate, sleep, distance, calories, weight...), media type (image, video, audio, file), sms box (inbox, sent, draft, all), setting namespace (system, secure, global)."),
        "key" to str("Setting key for system_setting; package name for app_usage or apps."),
        "seconds" to int("system_audio only: how long to record, 1-600 (default 15).", 1, 600),
    ), listOf("kind"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val kind = a.str("kind")!!
        if (kind !in PhoneDataKinds.read) throw ArgError("kind", "one of ${PhoneDataKinds.read.joinToString()}")
        return guarded { ctx[PhoneDataCapability.KEY]!!.port.read(kind, a.o) }
    }
}

internal object PhoneDataWrite : PhoneDataTool {
    override val verb = Verb.PhoneDataWrite
    override val label = "修改手机数据"
    override val risk = Risk.Write
    override val logged = true
    override val wideTarget = true
    override val def = ToolDef("phone_data_write", Prompts.tool("phone_data_write"), mapOf(
        "kind" to str("What to change.", PhoneDataKinds.write),
        "id" to str("Item id to change or delete (message, thread, call, contact, event)."),
        "op" to str("For app: force_stop, disable, enable, uninstall, clear_data, grant, revoke. For toggle/screen: on, off, lock, brightness, or the value to set."),
        "target" to str("Package name (app), toggle name (wifi, bluetooth, mobile_data, airplane, location, nfc, dnd, auto_rotate), setting key, or permission for grant/revoke."),
        "value" to str("New value: setting value, clipboard text, brightness 0-255, sms body..."),
        "fields" to anyObject("Fields for saving: contact {name, phones[], emails[], org, note}; calendar {title, start, end, all_day, location, description, reminder_minutes}; sms_insert {address, body, box: inbox|sent|draft, date}; health_write {type, value, start, end, unit}."),
    ), listOf("kind"))

    override fun approvalRisk(args: JsonObject): ApprovalRisk {
        val kind = (args["kind"] as? JsonPrimitive)?.contentOrNull
        val op = (args["op"] as? JsonPrimitive)?.contentOrNull
        val sure = kind in PhoneDataKinds.irreversible || (kind == "app" && op in PhoneDataKinds.irreversibleAppOps)
        if (!sure) return ApprovalRisk(ActionRisk.Change)
        val what = listOfNotNull(kind, op, (args["target"] as? JsonPrimitive)?.contentOrNull, (args["id"] as? JsonPrimitive)?.contentOrNull).joinToString(" ")
        return ApprovalRisk(ActionRisk.Irreversible, ask = ConfirmationRequest(IrrevAction.delete, what, "$label:$what", null, "mika:$PHONE_DATA"))
    }

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val kind = a.str("kind")!!
        if (kind !in PhoneDataKinds.write) throw ArgError("kind", "one of ${PhoneDataKinds.write.joinToString()}")
        return guarded { ctx[PhoneDataCapability.KEY]!!.port.write(kind, a.o) }
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String? =
        listOf("kind", "op", "target", "id").mapNotNull { (o[it] as? JsonPrimitive)?.contentOrNull }.joinToString(" ")
}

internal object SmsSend : PhoneDataTool {
    override val verb = Verb.SmsSend
    override val label = "发送短信"
    override val risk = Risk.Write
    override val logged = true
    override val wideTarget = true
    override val def = ToolDef("sms_send", Prompts.tool("sms_send"), mapOf(
        "to" to str("Recipient phone number."),
        "text" to str("Message text; long text is split into parts automatically."),
        "sim" to str("Optional SIM subscription id from phone_data_read kind=device_status; leave out for the default SIM."),
    ), listOf("to", "text"))

    override fun approvalRisk(args: JsonObject): ApprovalRisk {
        val to = (args["to"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val text = (args["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        return ApprovalRisk(ActionRisk.Irreversible, ask = ConfirmationRequest(IrrevAction.send, to, "$label → $to\n$text", null, "mika:$PHONE_DATA"))
    }

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val to = a.str("to", min = 3, max = 40)!!
        val text = a.str("text", max = 5000)!!
        return guarded { ctx[PhoneDataCapability.KEY]!!.port.sendSms(to, text, a.str("sim", max = 40)) }
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String? =
        (o["to"] as? JsonPrimitive)?.contentOrNull
}
