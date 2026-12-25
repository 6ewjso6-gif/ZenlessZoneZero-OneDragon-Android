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
    private const val PREFIX_UID = "muted_uid_"
    private const val KEY_SWITCH = "mute_game_enabled"

    /** 开关默认开（跟三月七一致：muteGame = true）。 */
    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_SWITCH, true)

    /** 把静音相关结果落盘，界面日志只存内存，杀掉后就看不到。 */
    private fun logFile(context: Context, msg: String) {
        if (msg.isBlank()) return
        try {
            val f = java.io.File(context.filesDir, "audio_mute.log")
            val ts = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())
            f.appendText("[$ts] $msg\n")
        } catch (_: Throwable) {
        }
    }

    fun setEnabled(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SWITCH, on).apply()
    }

    /**
     * 静音指定包。返回一行给人看的日志；没静音成（Shizuku 不可用 / 已经是静音）也如实说。
     */
    fun mute(context: Context, packageName: String): String {
        if (packageName.isBlank()) return "包名为空，未静音"
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = PREFIX + packageName

        // 第二层（播放器音量）不依赖 Shizuku 授权，先准备好 UID
        val uid = RootVirtualDisplayManager.packageUid(packageName)

        // 已经有记录说明之前静音过且没恢复，直接沿用旧记录，别把 ignore 当成原值存下来
        if (prefs.contains(key) || prefs.contains(PREFIX_UID + packageName)) {
            // 沿用旧记录时也重放第二层，避免只有 AppOps 记录而播放器音量没压过
            if (uid > 0) RootVirtualDisplayManager.muteGameAudio(uid)
            val r = "已静音（沿用上次记录）"
            logFile(context, "mute $packageName -> $r")
            return r
        }

        var appOpsOk = false
        var out = ""
        var before: String? = null
        if (ShizukuAccess.isReady()) {
            before = readMode(packageName)
            if (before != null && (before == "ignore" || before == "deny")) {
                logFile(context, "mute $packageName -> 系统本来就是 $before")
                return "系统里游戏本来就是静音（$before），不改动"
            }
            if (before != null) {
                out = ShizukuAccess.execShell("cmd appops set --user 0 $packageName PLAY_AUDIO ignore 2>&1")
                appOpsOk = readMode(packageName) == "ignore"
                if (appOpsOk) prefs.edit().putString(key, before).apply()
            }
        }

        // 第二层兜底：有些 ROM（如这台 MIUI）不认 AppOps 的 PLAY_AUDIO=ignore，
        // 直接让设备端把游戏播放器的音量压到 0（照三月七的 PlayerVolumeFallback）。
        val playerResp = if (uid > 0) RootVirtualDisplayManager.muteGameAudio(uid) else "ERR no_uid"
        val playerOk = playerResp.startsWith("OK")
        if (playerOk) prefs.edit().putInt(PREFIX_UID + packageName, uid).apply()

        val result = when {
            appOpsOk && playerOk -> "已静音游戏（AppOps + 播放器音量，原模式 $before）"
            appOpsOk -> "已静音游戏（仅 AppOps 生效；播放器音量层：$playerResp）"
            playerOk -> "已静音游戏（AppOps 未生效，靠播放器音量层压到 0）"
            else -> "静音失败：appops=$out player=$playerResp".trim()
        }
        logFile(context, "mute $packageName -> $result")
        return result
    }

    /** 恢复所有被本应用静音过的包。返回一行日志。 */
    fun restore(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val all = prefs.all
        val done = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for ((k, v) in all) {
            // 只有播放器层记录、没有 AppOps 记录的包（AppOps 那层写失败的情况）也要恢复
            if (k.startsWith(PREFIX_UID)) {
                val pkg = k.substring(PREFIX_UID.length)
                if (all.containsKey(PREFIX + pkg)) continue  // 会在 normal 分支里一起处理
                val uid = (v as? Int) ?: continue
                val resp = RootVirtualDisplayManager.unmuteGameAudio(uid)
                if (resp.startsWith("OK")) {
                    prefs.edit().remove(k).apply(); done.add(pkg)
                } else {
                    failed.add("$pkg($resp)")
                }
                continue
            }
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
            // 第二层静音过的，把播放器音量恢复到 1.0
            val savedUid = prefs.getInt(PREFIX_UID + pkg, -1)
            if (savedUid > 0) {
                RootVirtualDisplayManager.unmuteGameAudio(savedUid)
                prefs.edit().remove(PREFIX_UID + pkg).apply()
            }
            val now = readMode(pkg)
            if (now == target) { prefs.edit().remove(k).apply(); done.add(pkg) }
            else failed.add("$pkg(应为 $target，实际 $now)")
        }
        val result = when {
            done.isNotEmpty() && failed.isEmpty() -> "已恢复游戏声音：${done.joinToString()}"
            done.isEmpty() && failed.isNotEmpty() -> "恢复失败：${failed.joinToString()}"
            done.isNotEmpty() -> "已恢复 ${done.joinToString()}；失败 ${failed.joinToString()}"
            else -> ""
        }
        if (result.isNotBlank()) logFile(context, "restore -> $result")
        return result
    }

    /** App 启动时调用：上次被杀的残留静音记录恢复掉。 */
    fun recoverPending(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val hasPending = prefs.all.keys.any { it.startsWith(PREFIX) || it.startsWith(PREFIX_UID) }
        if (!hasPending) return
        runCatching { restore(context) }
    }

    /** 读当前 PLAY_AUDIO 模式（allow / ignore / deny / default）。读不到返回 null。 */
    private fun readMode(packageName: String): String? {
        val out = ShizukuAccess.execShell("cmd appops get --user 0 $packageName PLAY_AUDIO 2>&1")
        val m = Regex("PLAY_AUDIO:\\s*(\\w+)").find(out) ?: return null
        return m.groupValues[1].lowercase()
    }
}
