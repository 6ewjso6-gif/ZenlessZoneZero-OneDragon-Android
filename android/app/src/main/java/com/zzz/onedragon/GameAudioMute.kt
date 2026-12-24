package com.zzz.onedragon

import android.content.Context

/**
 * 运行时静音游戏（免 Root，走 Shizuku shell 身份改 AppOps）。
 *
 * 照 March7thAssistant 的做法：把游戏的 PLAY_AUDIO 改成 ignore，任务结束恢复原值。
 * 只影响这一个包，不影响其他应用和系统音量。
 *
 * 恢复记录写进 SharedPreferences，App 被杀也不会留下永久静音；
 * 下次启动时 [recoverPending] 会把上次没来得及恢复的包恢复掉。
 */
object GameAudioMute {
    private const val PREFS = "zzz_audio_mute"
    private const val PREFIX = "orig_mode_"
    private const val KEY_SWITCH = "mute_game_enabled"

    /** 开关默认开（跟三月七一致：muteGame = true）。 */
    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_SWITCH, true)

    fun setEnabled(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SWITCH, on).apply()
    }

    /**
     * 静音指定包。返回一行给人看的日志；没静音成（Shizuku 不可用 / 已经是静音）也如实说。
     */
    fun mute(context: Context, packageName: String): String {
        if (packageName.isBlank()) return "包名为空，未静音"
        if (!ShizukuAccess.isReady()) return "Shizuku 未授权，未静音游戏"
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = PREFIX + packageName
        // 已经有记录说明之前静音过且没恢复，直接沿用旧记录，别把 ignore 当成原值存下来
        if (prefs.contains(key)) return "已静音（沿用上次记录）"

        val before = readMode(packageName)
        if (before == null) return "读不到 PLAY_AUDIO，未静音"
        if (before == "ignore" || before == "deny") return "系统里游戏本来就是静音（$before），不改动"

        val out = ShizukuAccess.execShell("cmd appops set --user 0 $packageName PLAY_AUDIO ignore 2>&1")
        val after = readMode(packageName)
        if (after != "ignore") {
            // 写入没成功就别记恢复记录，避免把 allow 记成「原值」后无事可做
            return "静音失败：$out".trim()
        }
        prefs.edit().putString(key, before).apply()
        return "已静音游戏（原模式 $before）"
    }

    /** 恢复所有被本应用静音过的包。返回一行日志。 */
    fun restore(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val all = prefs.all
        val done = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for ((k, v) in all) {
            if (!k.startsWith(PREFIX)) continue
            val pkg = k.substring(PREFIX.length)
            val orig = v as? String ?: "allow"
            if (!ShizukuAccess.isReady()) {
                failed.add("$pkg(Shizuku 未授权)")
                continue
            }
            // 原值是什么就恢复成什么（allow / ignore / deny / default）
            val target = if (orig in setOf("allow", "ignore", "deny", "default")) orig else "allow"
            ShizukuAccess.execShell("cmd appops set --user 0 $pkg PLAY_AUDIO $target 2>&1")
            val now = readMode(pkg)
            if (now == target) { prefs.edit().remove(k).apply(); done.add(pkg) }
            else failed.add("$pkg(应为 $target，实际 $now)")
        }
        return when {
            done.isNotEmpty() && failed.isEmpty() -> "已恢复游戏声音：${done.joinToString()}"
            done.isEmpty() && failed.isNotEmpty() -> "恢复失败：${failed.joinToString()}"
            done.isNotEmpty() -> "已恢复 ${done.joinToString()}；失败 ${failed.joinToString()}"
            else -> ""
        }
    }

    /** App 启动时调用：上次被杀的残留静音记录恢复掉。 */
    fun recoverPending(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val hasPending = prefs.all.keys.any { it.startsWith(PREFIX) }
        if (!hasPending) return
        if (!ShizukuAccess.isReady()) return
        runCatching { restore(context) }
    }

    /** 读当前 PLAY_AUDIO 模式（allow / ignore / deny / default）。读不到返回 null。 */
    private fun readMode(packageName: String): String? {
        val out = ShizukuAccess.execShell("cmd appops get --user 0 $packageName PLAY_AUDIO 2>&1")
        val m = Regex("PLAY_AUDIO:\\s*(\\w+)").find(out) ?: return null
        return m.groupValues[1].lowercase()
    }
}
