package com.zzz.onedragon

import android.content.Context
import android.graphics.Bitmap
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.File
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/** 设备端虚拟屏服务管理：优先用 Shizuku（免 Root），失败时回退 Root（su）。 */
object RootVirtualDisplayManager {
    private const val HOST = "127.0.0.1"
    private const val FRAME_PORT = 27016
    private const val INPUT_PORT = 27015
    private const val TMP_JAR = "/data/local/tmp/zzz-device-service.jar"
    private const val TMP_SO = "/data/local/tmp/libuinput_gamepad.so"

    /** 当前使用的提权方式：shizuku / root / none。 */
    @Volatile
    var activeMode: String = "none"
        private set

    fun checkRoot(): Boolean {
        return try {
            val p = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor() == 0 && out.contains("uid=0")
        } catch (_: Exception) {
            false
        }
    }

    fun isShizukuReady(): Boolean = ShizukuAccess.isReady()

    /** 启动设备端服务：Shizuku 优先，其次 Root。 */
    fun startService(context: Context): String {
        val ping = pingFrameService()
        if (ping != null && serviceProtocol() >= 2) {
            activeMode = if (ShizukuAccess.isReady()) "shizuku" else if (checkRoot()) "root" else activeMode
            return "已运行：虚拟屏就绪"
        }
        if (ping != null) {
            // 正在跑的是旧版服务：没有静音命令，先停掉再拉起新版
            killOldService()
        }
        if (isShizukuReady()) {
            val res = startViaShizuku(context)
            if (res.startsWith("OK")) {
                activeMode = "shizuku"
                return res
            }
            val rootRes = startViaRoot(context)
            if (rootRes.startsWith("OK")) {
                activeMode = "root"
                return rootRes
            }
            return "Shizuku 启动失败：$res；Root 也失败：$rootRes"
        }
        if (checkRoot()) {
            val rootRes = startViaRoot(context)
            if (rootRes.startsWith("OK")) activeMode = "root"
            return rootRes
        }
        return "ERR 未授权 Shizuku 且无 Root 权限"
    }

    @Volatile
    private var shizukuProcess: ShizukuProcess? = null

    private fun startViaShizuku(context: Context): String {
        val apk = context.applicationInfo.sourceDir
        // 第一步：用 Shizuku 的 shell 身份从 APK 提取设备端 dex 和手柄 native 库。
        val extractCmd = buildString {
            append("unzip -o -p '").append(apk).append("' assets/zzz-device-service.jar > '").append(TMP_JAR).append("'; ")
            append("unzip -o -p '").append(apk).append("' lib/arm64-v8a/libuinput_gamepad.so > '").append(TMP_SO).append("'; ")
            append("chmod 644 '").append(TMP_JAR).append("'; chmod 755 '").append(TMP_SO).append("'")
        }
        try {
            val p = ShizukuAccess.newProcess(arrayOf("/system/bin/sh", "-c", extractCmd))
            p.waitFor()
            p.close()
        } catch (e: Exception) {
            return "ERR Shizuku 释放文件失败: ${e.message}"
        }
        // 第二步：直接用 Shizuku 启动 app_process（进程常驻，由 App 持有句柄）。
        return try {
            val shellCmd = "CLASSPATH='$TMP_JAR' exec /system/bin/app_process /system/bin --nice-name=zzz-ds " +
                "com.zzz.onedragon.deviceservice.Main --width 1920 --height 1080 --dpi 320 " +
                "--port $FRAME_PORT --lib-dir /data/local/tmp"
            val proc = ShizukuAccess.newProcess(arrayOf("/system/bin/sh", "-c", shellCmd))
            shizukuProcess = proc
            val logLines = java.util.Collections.synchronizedList(ArrayList<String>())
            Thread {
                try {
                    proc.stdout.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            if (logLines.size > 50) logLines.removeAt(0)
                            logLines.add(line)
                        }
                    }
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true }.start()
            Thread {
                try {
                    proc.stderr.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            if (logLines.size > 50) logLines.removeAt(0)
                            logLines.add(line)
                        }
                    }
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true }.start()
            waitForFrame("") { logLines.joinToString("\n") }
        } catch (e: Exception) {
            "ERR Shizuku 启动设备服务失败: ${e.message}"
        }
    }

    private fun startViaRoot(context: Context): String {
        val localJar = File(context.filesDir, "zzz-device-service.jar")
        try {
            context.assets.open("zzz-device-service.jar").use { inp ->
                localJar.outputStream().use { out -> inp.copyTo(out) }
            }
        } catch (e: Exception) {
            return "ERR 释放设备端服务失败: ${e.message}"
        }

        val localSo = File(context.filesDir, "libuinput_gamepad.so")
        val nativeSo = File(context.applicationInfo.nativeLibraryDir, "libuinput_gamepad.so")
        if (nativeSo.exists()) {
            nativeSo.copyTo(localSo, overwrite = true)
        } else {
            try {
                java.util.zip.ZipFile(context.applicationInfo.sourceDir).use { zip ->
                    val entry = zip.getEntry("lib/arm64-v8a/libuinput_gamepad.so")
                        ?: zip.getEntry("lib/armeabi-v7a/libuinput_gamepad.so")
                    if (entry != null) {
                        zip.getInputStream(entry).use { inp ->
                            localSo.outputStream().use { out -> inp.copyTo(out) }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        val cmd = """
            cp '${localJar.absolutePath}' '$TMP_JAR' &&
            chmod 644 '$TMP_JAR' &&
            ( [ -f '${localSo.absolutePath}' ] && cp '${localSo.absolutePath}' '$TMP_SO' && chmod 755 '$TMP_SO' || true ) &&
            nohup env CLASSPATH='$TMP_JAR' app_process / com.zzz.onedragon.deviceservice.Main --width 1920 --height 1080 --dpi 320 --port $FRAME_PORT --lib-dir '/data/local/tmp' >/data/local/tmp/zzz_ds.log 2>&1 </dev/null &
        """.trimIndent()
        try {
            val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
            p.waitFor()
        } catch (e: Exception) {
            return "ERR su 执行失败: ${e.message}"
        }
        return waitForFrame("/data/local/tmp/zzz_ds.log") { t ->
            try {
                ProcessBuilder("su", "-c", "cat '$t' 2>/dev/null | tail -n 10")
                    .redirectErrorStream(true).start().inputStream.bufferedReader().readText()
            } catch (_: Exception) {
                ""
            }
        }
    }

    /** 轮询端口等待设备端服务就绪；超时才读取日志。 */
    private fun waitForFrame(logPath: String, readLog: (String) -> String): String {
        repeat(50) {
            Thread.sleep(200)
            pingFrameService()?.let { return "OK $it" }
        }
        val tail = readLog(logPath)
        return "ERR 等待设备端服务超时：$tail"
    }

    fun stopService(): String {
        val resp = sendLine(FRAME_PORT, "QUIT")
        shizukuProcess?.destroy()
        shizukuProcess = null
        activeMode = "none"
        return resp ?: "已停止"
    }

    fun pingFrameService(): String? {
        val resp = sendLine(FRAME_PORT, "PING") ?: return null
        return if (resp.startsWith("OK")) resp else null
    }

    /** 常驻设备服务的协议版本；旧进程不懂静音命令，必须重启换成新的。 */
    private fun serviceProtocol(): Int {
        val resp = pingFrameService() ?: return -1
        val m = Regex("protocol=(\\d+)").find(resp) ?: return 0
        return m.groupValues[1].toIntOrNull() ?: 0
    }

    /** 杀掉旧的常驻设备服务（版本落后时调用）。 */
    private fun killOldService() {
        val cmd = "pkill -f com.zzz.onedragon.deviceservice.Main 2>/dev/null; sleep 0.3"
        runCatching {
            if (ShizukuAccess.isReady()) ShizukuAccess.execShell(cmd)
            else if (checkRoot()) ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start().waitFor()
        }
    }

    fun pingGamepad(): String? {
        return sendLine(FRAME_PORT, "GP_PING")
    }

    fun pingInputServer(): String? {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(HOST, INPUT_PORT), 1200)
                s.soTimeout = 1500
                val br = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
                val greeting = br.readLine() ?: return null
                if (!greeting.startsWith("READY")) return "异常握手: $greeting"
                s.getOutputStream().write("state\n".toByteArray(StandardCharsets.UTF_8))
                s.getOutputStream().flush()
                br.readLine()
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 把本应用和游戏加入系统电池白名单，避免 MIUI/HyperOS 的「游戏加速」清理后台时把脚本一起清掉。
     * 用 Shizuku 的 shell 身份执行 dumpsys deviceidle whitelist +包名（不需要 Root）。
     */
    fun addToBatteryWhitelist(vararg packages: String): String {
        if (!ShizukuAccess.isReady()) return ""
        val sb = StringBuilder()
        for (pkg in packages) {
            if (pkg.isBlank()) continue
            val out = ShizukuAccess.execShell("dumpsys deviceidle whitelist +$pkg 2>&1")
            sb.append(pkg).append('=').append(out.trim()).append(';')
        }
        return sb.toString()
    }

    fun launchGame(packageName: String): String {
        return sendLine(FRAME_PORT, "LAUNCH $packageName") ?: "ERR 虚拟屏服务未连接"
    }

    fun sendClick(x1920: Int, y1080: Int): Boolean {
        // 虚拟屏内游戏走原生触摸 TAP（不依赖 LSPosed 键鼠注入）
        val tapResp = sendLine(FRAME_PORT, "TAP $x1920 $y1080")
        if (tapResp != null && tapResp.startsWith("OK")) return true
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(HOST, INPUT_PORT), 1000)
                s.soTimeout = 1500
                val br = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
                val greeting = br.readLine() ?: return false
                if (!greeting.startsWith("READY")) return false
                val out = s.getOutputStream()
                out.write("pos $x1920 $y1080\n".toByteArray(StandardCharsets.UTF_8))
                out.flush()
                br.readLine()
                out.write("click left 100\n".toByteArray(StandardCharsets.UTF_8))
                out.flush()
                br.readLine()?.startsWith("OK") == true
            }
        } catch (_: Exception) {
            false
        }
    }

    // 预览连接复用：只建一条连接，避免每帧新建 socket 和 8MB 拷贝造成掉帧
    private var pvSocket: Socket? = null
    private var pvIn: DataInputStream? = null
    private var pvOut: java.io.OutputStream? = null
    private val pvLock = Any()
    @Volatile
    private var pvLastSeq: Long = 0L

    /** 读取最新预览帧；缩到 480x270 用于界面展示，最多每 500ms 抓一次。 */
    fun fetchPreviewBitmap(): Bitmap? {
        return synchronized(pvLock) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - pvLastSeq < 450L) return null
            try {
                if (pvSocket == null || pvSocket!!.isClosed) {
                    val s = Socket()
                    s.connect(InetSocketAddress(HOST, FRAME_PORT), 1200)
                    s.soTimeout = 2500
                    s.tcpNoDelay = true
                    pvSocket = s
                    pvOut = s.getOutputStream()
                    pvIn = DataInputStream(s.getInputStream())
                }
                pvOut!!.write("FRAME\n".toByteArray(StandardCharsets.UTF_8))
                pvOut!!.flush()

                val dis = pvIn!!
                val hdr = ByteArray(12)
                dis.readFully(hdr)
                val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
                val w = bb.int
                val h = bb.int
                val len = bb.int
                if (w <= 0 || h <= 0 || len < w * h * 4) return null

                val rgba = ByteArray(len)
                dis.readFully(rgba)
                pvLastSeq = now
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.copyPixelsFromBuffer(ByteBuffer.wrap(rgba))
                // 直接缩到展示尺寸，避免全尺寸 Bitmap 占内存卡顿
                Bitmap.createScaledBitmap(bmp, 480, 270, true).also {
                    if (it !== bmp) bmp.recycle()
                }
            } catch (_: Exception) {
                try { pvSocket?.close() } catch (_: Exception) {}
                pvSocket = null; pvIn = null; pvOut = null
                null
            }
        }
    }

    private val gpExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var gpSocket: Socket? = null
    private var gpOut: java.io.OutputStream? = null
    private var gpIn: BufferedReader? = null
    private var gpLastActiveMs: Long = 0L

    fun sendGamepadState(
        buttons: Int,
        hatX: Int,
        hatY: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
        lt: Int,
        rt: Int,
    ) {
        val anyActive = (buttons != 0 || hatX != 0 || hatY != 0 || lx != 0 || ly != 0 || rx != 0 || ry != 0 || lt != 0 || rt != 0)
        val cmd = "GP $buttons $hatX $hatY $lx $ly $rx $ry $lt $rt\n"
        gpExecutor.execute {
            val now = android.os.SystemClock.uptimeMillis()
            if (!anyActive && gpLastActiveMs > 0L) {
                val elapsed = now - gpLastActiveMs
                if (elapsed in 0L..99L) {
                    try { Thread.sleep(100L - elapsed) } catch (_: InterruptedException) {}
                }
            }
            repeat(2) { attempt ->
                try {
                    val s = gpSocket?.takeIf { !it.isClosed && it.isConnected } ?: Socket().also { sock ->
                        sock.connect(InetSocketAddress(HOST, FRAME_PORT), 1000)
                        sock.soTimeout = 1500
                        sock.tcpNoDelay = true
                        gpSocket = sock
                        gpOut = sock.getOutputStream()
                        gpIn = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
                    }
                    gpOut!!.write(cmd.toByteArray(StandardCharsets.UTF_8))
                    gpOut!!.flush()
                    gpIn!!.readLine()
                    if (anyActive) gpLastActiveMs = android.os.SystemClock.uptimeMillis()
                    return@execute
                } catch (e: Exception) {
                    android.util.Log.e("ZZZ_VGP", "gp err attempt=$attempt: ${e.message}", e)
                    try { gpSocket?.close() } catch (_: Exception) {}
                    gpSocket = null
                    gpOut = null
                    gpIn = null
                    if (attempt == 1) return@execute
                }
            }
        }
    }

    /** 第二层静音：让设备端把指定 UID 的播放器音量压到 0（AppOps 不生效时的兜底）。 */
    fun muteGameAudio(uid: Int): String {
        return sendLine(FRAME_PORT, "MUTEAUDIO $uid")?.trim() ?: "ERR device_service_unavailable"
    }

    /** 恢复指定 UID 的播放器音量。 */
    fun unmuteGameAudio(uid: Int): String {
        return sendLine(FRAME_PORT, "UNMUTEAUDIO $uid")?.trim() ?: "ERR device_service_unavailable"
    }

    /** 用 package 名查 UID：优先问常驻设备服务（shell 身份），不行再走 Shizuku。 */
    fun packageUid(packageName: String): Int {
        if (packageName.isBlank()) return -1
        val resp = sendLine(FRAME_PORT, "PACKAGEUID $packageName")?.trim() ?: ""
        val m = Regex("OK uid=(\\d+)").find(resp)
        if (m != null) return m.groupValues[1].toIntOrNull() ?: -1
        if (!ShizukuAccess.isReady()) return -1
        val out = ShizukuAccess.execShell("cmd package list packages -U $packageName 2>&1")
        val m2 = Regex("package:$packageName\\s+uid:(\\d+)").find(out) ?: return -1
        return m2.groupValues[1].toIntOrNull() ?: -1
    }

    private fun sendLine(port: Int, line: String): String? {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(HOST, port), 1500)
                s.soTimeout = 3000
                s.getOutputStream().write("$line\n".toByteArray(StandardCharsets.UTF_8))
                s.getOutputStream().flush()
                BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)).readLine()
            }
        } catch (_: Exception) {
            null
        }
    }
}
