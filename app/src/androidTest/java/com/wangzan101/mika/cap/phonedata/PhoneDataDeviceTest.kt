package com.wangzan101.mika.cap.phonedata

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.cap.phone.a11y.DeviceSupport
import com.wangzan101.mika.core.screen.uistate.ActionResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 手机数据直读直写、录系统声音、接手用户屏上的 App:在真机上过一遍(需要内置助手)。
 * 读的每一类要么读到,要么如实报缺什么;写只做剪贴板这种能还原的。
 */
@RunWith(AndroidJUnit4::class)
class PhoneDataDeviceTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MikaApp
    private fun args(vararg p: Pair<String, Any>) = JsonObject(p.associate { (k, v) -> k to if (v is Number) JsonPrimitive(v) else JsonPrimitive(v.toString()) })
    private fun JsonObject.ok() = this["ok"]?.jsonPrimitive?.content == "true"

    @Test fun grantsAndReadsEveryKind() = runBlocking<Unit> {
        DeviceSupport.shell()
        val missing = app.phoneData.grantAll()
        Log.i(TAG, "grant missing=$missing status=${app.phoneData.status()}")
        val kinds = listOf(
            "sms" to args("limit" to 3), "call_log" to args("limit" to 3), "contacts" to args("limit" to 3),
            "calendar" to args("limit" to 3), "health" to args("type" to "steps"), "media" to args("limit" to 3),
            "clipboard" to args(), "device_status" to args(), "location" to args(), "app_usage" to args("limit" to 3),
            "apps" to args("query" to "settings"), "system_setting" to args("target" to "screen_brightness"),
            "notifications" to args("limit" to 3),
        )
        val failed = mutableListOf<String>()
        for ((kind, a) in kinds) {
            val r = app.phoneData.read(kind, a)
            Log.i(TAG, "read $kind -> ${r.toString().take(600)}")
            if (!r.ok()) failed += "$kind:${r["error"]}"
        }
        Log.i(TAG, "read failures=$failed")
        // 这几类在授完权后必须读得到
        for (k in listOf("device_status", "apps", "system_setting", "clipboard")) assertTrue("$k failed: $failed", failed.none { it.startsWith("$k:") })
    }

    @Test fun clipboardRoundTrip() = runBlocking<Unit> {
        DeviceSupport.shell()
        val before = app.phoneData.read("clipboard", args())
        val w = app.phoneData.write("clipboard", args("value" to "mika-device-test"))
        Log.i(TAG, "clipboard write -> $w")
        assertTrue(w.toString(), w.ok())
        val r = app.phoneData.read("clipboard", args())
        assertTrue(r.toString(), r.toString().contains("mika-device-test"))
        Log.i(TAG, "clipboard before=$before")
    }

    @Test fun recordsSystemAudio() = runBlocking<Unit> {
        DeviceSupport.shell()
        val r = app.phoneData.read("system_audio", args("seconds" to 3))
        Log.i(TAG, "system_audio -> $r")
        assertTrue(r.toString(), r.ok())
    }

    @Test fun takesAndReturnsUserApp() = runBlocking<Unit> {
        val shell = DeviceSupport.shell()
        DeviceSupport.resetScreens()
        DeviceSupport.sh("am start -W --display 0 -a android.settings.SETTINGS")
        Thread.sleep(1500)
        val agent = DeviceSupport.newAgent()
        try {
            val took = agent.screen.takeUserApp()
            Log.i(TAG, "take -> $took")
            assertTrue(took.toString(), took is ActionResult.Ok)
            val snap = agent.screen.snapshot()
            Log.i(TAG, "adopted package=${snap.packageName}")
            assertEquals("com.android.settings", snap.packageName)
            val back = agent.screen.presentToUser()
            Log.i(TAG, "present -> $back main=${DeviceSupport.mainScreenState(shell)}")
            assertTrue(back.toString(), back is ActionResult.Ok)
        } finally {
            agent.release()
            // 设置留在用户屏上时,后面的测试在虚拟屏开设置会被当成「用户正在用」拒掉
            DeviceSupport.resetScreens()
        }
    }

    private companion object { const val TAG = "PhoneDataDeviceTest" }
}
