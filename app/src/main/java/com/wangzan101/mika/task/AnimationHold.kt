package com.wangzan101.mika.task

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import com.wangzan101.mika.shell.IMikaShell

/** 读写系统的一项全局设置;值为 null 表示没设过这一项(写 null 就是删掉它)。 */
interface GlobalSettingPort {
    fun read(key: String): String?
    fun write(key: String, value: String?): Boolean
}

/**
 * 有 WRITE_SECURE_SETTINGS(内置助手授过)时在本进程里直接读写,不靠助手活着;没有时经助手跑 `settings` 命令。
 * 助手也没有就读写不了,返回 null / false。
 */
class GlobalSettings(private val context: Context, private val shell: () -> IMikaShell?) : GlobalSettingPort {
    private val direct get() = context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    override fun read(key: String): String? =
        runCatching { Settings.Global.getString(context.contentResolver, key) }.getOrNull()

    override fun write(key: String, value: String?): Boolean {
        if (direct) {
            val ok = runCatching { Settings.Global.putString(context.contentResolver, key, value) }.getOrDefault(false)
            if (ok) return true
        }
        val s = shell() ?: return false
        require(key.all { it.isLetterOrDigit() || it == '_' }) { "bad key: $key" }
        val cmd = if (value == null) "settings delete global $key" else {
            require(value.all { it.isDigit() || it == '.' }) { "bad value: $value" }
            "settings put global $key $value"
        }
        return runCatching { s.runCommand(cmd).getInt("exitCode", -1) == 0 }.getOrDefault(false)
    }
}

/**
 * 任务期间把系统动画(窗口、过渡、动画时长)关成 0,页面切换不用等动画播完;任务都结束后还原用户原来的值。
 * 改之前先把原值写进 [store](同步落盘):进程被杀、助手断开时也能在下次恢复时还原。
 * 已经有记录(另一个任务关着,或上次没还原)时不再覆盖原值。用户本来就全关着的不记、不动。
 */
class AnimationHold(private val port: GlobalSettingPort, private val store: MarkerStore) {
    @Synchronized
    fun hold(): Boolean {
        if (store.load() == null) {
            val original = KEYS.associateWith { port.read(it) }
            if (original.values.all { it.isOff() }) return true
            store.save(original)
        }
        return KEYS.map { port.write(it, OFF) }.all { it }
    }

    /** 按记录还原;还原不了的留在记录里下次再试。没有记录视为已还原。 */
    @Synchronized
    fun restore(): Boolean {
        val saved = store.load() ?: return true
        // 用户在任务期间自己改过(不再是 0)的不动
        val left = saved.filterNot { (key, value) -> !port.read(key).isOff() || port.write(key, value) }
        if (left.isEmpty()) store.clear() else store.save(left)
        return left.isEmpty()
    }

    val holding: Boolean get() = store.load() != null

    companion object {
        val KEYS = listOf(
            Settings.Global.WINDOW_ANIMATION_SCALE,
            Settings.Global.TRANSITION_ANIMATION_SCALE,
            Settings.Global.ANIMATOR_DURATION_SCALE,
        )
        const val OFF = "0"

        private fun String?.isOff() = this?.toFloatOrNull() == 0f
    }
}
