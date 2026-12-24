package com.zzz.onedragon

import android.graphics.Bitmap
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku

data class OneDragonAppItem(
    val appId: String,
    val appName: String,
    val enabled: Boolean,
    val runStatus: Int = 0,
    val hasSettings: Boolean = false
)

data class SingleAppItem(
    val appId: String,
    val appName: String,
    val defaultGroup: Boolean,
    val hasSettings: Boolean = false
)

data class InstanceItem(
    val idx: Int,
    val name: String,
    val active: Boolean
)

/** 设备端权限状态。 */
enum class PrivilegeState { CHECKING, NO_SHIZUKU, SHIZUKU_NOT_AUTHORIZED, READY }

object TaskRuntime {
    var isRunning by mutableStateOf(false)
    var isPaused by mutableStateOf(false)
    var runningLabel by mutableStateOf("")
    var logs by mutableStateOf("")
    fun append(msg: String) {
        if (msg.isEmpty()) return
        val next = logs + msg + "\n"
        logs = if (next.length > 16000) next.takeLast(12000) else next
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 捕获未处理异常，把原因写进日志文件 + 界面，避免"闪退"无从排查
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val f = java.io.File(filesDir, "last_crash.txt")
                f.writeText("${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())}\n" +
                    android.util.Log.getStackTraceString(throwable))
                TaskRuntime.append("[崩溃] ${throwable.javaClass.simpleName}: ${throwable.message}")
            }
            prev?.uncaughtException(thread, throwable)
        }
        setContent {
            OneDragonTheme {
                OneDragonApp(this)
            }
        }
    }
}

private object Py {
    fun module() = Python.getInstance().getModule("zzz_od.android_entry")
}

@Composable
private fun OneDragonApp(activity: ComponentActivity) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }
    var privilege by remember { mutableStateOf(PrivilegeState.CHECKING) }
    var vdReady by remember { mutableStateOf(false) }
    var vdStatus by remember { mutableStateOf("未启动") }
    var vdError by remember { mutableStateOf<String?>(null) }
    var workDir by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var previewOn by remember { mutableStateOf(true) }
    var oneDragonApps by remember { mutableStateOf<List<OneDragonAppItem>>(emptyList()) }
    var standaloneApps by remember { mutableStateOf<List<SingleAppItem>>(emptyList()) }
    var dailyApps by remember { mutableStateOf<List<SingleAppItem>>(emptyList()) }
    var instances by remember { mutableStateOf<List<InstanceItem>>(emptyList()) }
    var gameRegion by remember { mutableStateOf("cn") }
    var controlMode by remember { mutableStateOf("gamepad") }
    var gameSettings by remember { mutableStateOf<JSONArray>(JSONArray()) }
    var editingApp by remember { mutableStateOf<Pair<String, String>?>(null) }
    var expandedStandalone by remember { mutableStateOf(false) }

    fun refreshPrivilege() {
        privilege = when {
            !ShizukuAccess.isBinderAvailable() -> PrivilegeState.NO_SHIZUKU
            !ShizukuAccess.isAuthorized() || !ShizukuAccess.isVersionSupported() -> PrivilegeState.SHIZUKU_NOT_AUTHORIZED
            else -> PrivilegeState.READY
        }
    }

    fun appendLog(msg: String) = TaskRuntime.append(msg)

    suspend fun loadPython(workDir: String) {
        val od = JSONArray(Py.module().callAttr("get_one_dragon_apps", workDir).toString())
        val ods = buildList {
            for (i in 0 until od.length()) {
                val o = od.getJSONObject(i)
                add(OneDragonAppItem(o.getString("app_id"), o.getString("app_name"), o.getBoolean("enabled"), o.optInt("run_status", 0), o.optBoolean("has_settings", false)))
            }
        }
        val all = JSONObject(Py.module().callAttr("get_all_apps", workDir).toString())
        fun parseList(arr: JSONArray): List<SingleAppItem> = buildList {
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                add(SingleAppItem(o.getString("app_id"), o.getString("app_name"), o.getBoolean("default_group"), o.optBoolean("has_settings", false)))
            }
        }
        val cfg = JSONObject(Py.module().callAttr("get_settings", workDir).toString())
        val insts = buildList {
            val arr = cfg.getJSONArray("instances")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                add(InstanceItem(o.getInt("idx"), o.getString("name"), o.getBoolean("active")))
            }
        }
        val gs = JSONArray(Py.module().callAttr("get_game_settings", workDir).toString())
        withContext(Dispatchers.Main) {
            oneDragonApps = ods
            standaloneApps = parseList(all.getJSONArray("standalone"))
            dailyApps = parseList(all.getJSONArray("daily"))
            instances = insts
            gameRegion = cfg.optString("game_region", "cn")
            controlMode = cfg.optString("control_mode", "gamepad")
            gameSettings = gs
        }
    }

    LaunchedEffect(Unit) {
        refreshPrivilege()
        if (ShizukuAccess.isBinderAvailable() && !ShizukuAccess.isAuthorized()) {
            runCatching { ShizukuAccess.requestPermission() }
        }
        withContext(Dispatchers.IO) {
            // 上次被杀没来得及恢复的静音要补上，避免游戏一直没声音
            runCatching { GameAudioMute.recoverPending(context) }
            try {
                val dir = AssetExtractor.ensureExtracted(context)
                withContext(Dispatchers.Main) { workDir = dir.absolutePath }
                loadPython(dir.absolutePath)
                withContext(Dispatchers.Main) { appendLog("资源加载完成") }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) { appendLog("[初始化失败] ${t.message}") }
            }
        }
    }

    val permListener = remember {
        Shizuku.OnRequestPermissionResultListener { _, _ -> refreshPrivilege() }
    }
    val binderListener = remember {
        Shizuku.OnBinderReceivedListener {
            refreshPrivilege()
            if (ShizukuAccess.isBinderAvailable() && !ShizukuAccess.isAuthorized()) {
                runCatching { ShizukuAccess.requestPermission() }
            }
        }
    }
    DisposableEffect(Unit) {
        runCatching { Shizuku.addRequestPermissionResultListener(permListener) }
        ShizukuAccess.addBinderReceivedListener(binderListener)
        onDispose {
            runCatching { Shizuku.removeRequestPermissionResultListener(permListener) }
            ShizukuAccess.removeBinderReceivedListener(binderListener)
        }
    }

    // 轮询 Shizuku 状态与设备服务状态（空闲时才轮询，避免运行时拖慢输入）
    LaunchedEffect(Unit) {
        while (true) {
            refreshPrivilege()
            if (!TaskRuntime.isRunning) {
                val vd = withContext(Dispatchers.IO) { RootVirtualDisplayManager.pingFrameService() }
                vdReady = vd != null
                vdStatus = vd ?: "未启动"
            }
            delay(2000)
        }
    }

    // 预览画面轮询：仅在首页且预览开启时抓帧，运行中也能看（只读，不注入点击）
    LaunchedEffect(tab, previewOn, vdReady) {
        if (tab != 0 || !previewOn || !vdReady) {
            preview = null
            return@LaunchedEffect
        }
        while (true) {
            val bmp = withContext(Dispatchers.IO) { RootVirtualDisplayManager.fetchPreviewBitmap() }
            if (bmp != null) preview = bmp
            delay(300)
        }
    }

    // 日志轮询
    LaunchedEffect(workDir) {
        if (workDir == null) return@LaunchedEffect
        while (true) {
            delay(1000)
            try {
                val raw = withContext(Dispatchers.IO) { Py.module().callAttr("poll_logs").toString() }
                val arr = JSONArray(raw)
                val lines = buildList { for (i in 0 until arr.length()) add(arr.getString(i)) }
                if (lines.isNotEmpty()) appendLog(lines.joinToString("\n"))
                val state = withContext(Dispatchers.IO) { JSONObject(Py.module().callAttr("get_run_state").toString()) }
                TaskRuntime.isRunning = state.optBoolean("running", false)
                TaskRuntime.isPaused = state.optBoolean("paused", false)
                val lbl = state.optString("label", "")
                if (lbl.isNotEmpty()) TaskRuntime.runningLabel = lbl
            } catch (_: Throwable) {
            }
        }
    }

    fun runTask(label: String, block: (String) -> String) {
        val dir = workDir
        if (dir == null) {
            Toast.makeText(context, "资源尚未解压完成，请稍候", Toast.LENGTH_SHORT).show()
            return
        }
        TaskRuntime.isRunning = true
        TaskRuntime.isPaused = false
        TaskRuntime.runningLabel = label
        OneDragonForegroundService.start(activity, label)
        appendLog("▶ 开始：$label")
        scope.launch(Dispatchers.IO) {
            try {
                val res = block(dir)
                withContext(Dispatchers.Main) { appendLog("✓ 完成 [$label]: $res") }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) { appendLog("✗ 失败 [$label]: ${t.message}") }
            } finally {
                // 任务结束（正常完成 / 失败 / 停止）都要恢复游戏声音，否则游戏会一直静音
                val muteLog = withContext(Dispatchers.IO) {
                    runCatching { GameAudioMute.restore(context) }.getOrNull().orEmpty()
                }
                if (muteLog.isNotBlank()) {
                    withContext(Dispatchers.Main) { appendLog("[声音] $muteLog") }
                }
                OneDragonForegroundService.stop(activity)
                withContext(Dispatchers.Main) {
                    TaskRuntime.isRunning = false
                    TaskRuntime.isPaused = false
                    TaskRuntime.runningLabel = ""
                }
            }
        }
    }

    fun ensureVirtualDisplayThen(after: () -> Unit) {
        scope.launch(Dispatchers.IO) {
            val ping = runCatching { RootVirtualDisplayManager.pingFrameService() }.getOrNull()
            if (ping != null) {
                withContext(Dispatchers.Main) { vdReady = true; after() }
                return@launch
            }
            val res = runCatching { RootVirtualDisplayManager.startService(context) }
                .getOrElse { "ERR ${it.javaClass.simpleName}: ${it.message}" }
            withContext(Dispatchers.Main) {
                appendLog("[虚拟屏] $res")
                if (res.startsWith("OK")) {
                    vdReady = true
                    vdError = null
                    after()
                } else {
                    vdError = res.removePrefix("ERR ").take(600)
                    Toast.makeText(context, res, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun startOneDragon() {
        val pkg = gamePackageFor(gameRegion)
        ensureVirtualDisplayThen {
            runTask("一条龙日常") { dir ->
                // 先把本应用和游戏加入系统电池白名单，避免 MIUI「游戏加速」清理后台时把脚本一起清掉
                runCatching {
                    val wl = RootVirtualDisplayManager.addToBatteryWhitelist(context.packageName, pkg)
                    if (wl.isNotBlank()) appendLog("[白名单] $wl")
                }
                // 跟三月七一样默认运行时静音游戏（只静音游戏，不影响其他应用，任务结束自动恢复）
                if (GameAudioMute.isEnabled(context)) {
                    val muteMsg = runCatching { GameAudioMute.mute(context, pkg) }.getOrDefault("")
                    if (muteMsg.isNotBlank()) appendLog("[声音] $muteMsg")
                }
                runCatching { RootVirtualDisplayManager.launchGame(pkg) }
                Py.module().callAttr("run_one_dragon", dir).toString()
            }
        }
    }

    var openRegionPicker by remember { mutableStateOf(false) }
    var openControlPicker by remember { mutableStateOf(false) }
    var muteGame by remember { mutableStateOf(GameAudioMute.isEnabled(context)) }

    BackHandler(openRegionPicker) { openRegionPicker = false }
    BackHandler(openControlPicker) { openControlPicker = false }
    // 执行一条龙期间拦住返回键：脚本运行时的误触或外部注入的 BACK 会直接把应用退到桌面，
    // 看起来像任务中断。要停止请用界面上的「停止」按钮。
    BackHandler(enabled = TaskRuntime.isRunning && !openRegionPicker && !openControlPicker) {
        Toast.makeText(context, "任务执行中，已拦截返回键；要停止请点「停止」", Toast.LENGTH_SHORT).show()
    }

    if (openRegionPicker) {
        RegionPickerPage(
            current = gameRegion,
            onBack = { openRegionPicker = false },
            onSelect = { region ->
                gameRegion = region
                openRegionPicker = false
                workDir?.let { dir ->
                    scope.launch(Dispatchers.IO) {
                        runCatching { Py.module().callAttr("update_settings", dir, JSONObject().put("game_region", region).toString()) }
                    }
                }
            }
        )
        return
    }
    if (openControlPicker) {
        ControlPickerPage(
            current = controlMode,
            onBack = { openControlPicker = false },
            onSelect = { mode ->
                controlMode = mode
                openControlPicker = false
                workDir?.let { dir ->
                    scope.launch(Dispatchers.IO) {
                        runCatching { Py.module().callAttr("update_settings", dir, JSONObject().put("control_mode", mode).toString()) }
                    }
                }
            }
        )
        return
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                NavigationBarItem(
                    selected = tab == 0, onClick = { tab = 0 },
                    icon = { Icon(ZzzIcons.Home, null) }, label = { Text("首页") },
                    colors = navColors(),
                )
                NavigationBarItem(
                    selected = tab == 1, onClick = { tab = 1 },
                    icon = { Icon(ZzzIcons.Tasks, null) }, label = { Text("任务") },
                    colors = navColors(),
                )
                NavigationBarItem(
                    selected = tab == 2, onClick = { tab = 2 },
                    icon = { Icon(ZzzIcons.Settings, null) }, label = { Text("设置") },
                    colors = navColors(),
                )
            }
        }
    ) { inner ->
        Column(modifier = Modifier.fillMaxSize().padding(inner)) {
            if (TaskRuntime.isRunning) {
                Row(
                    modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        if (TaskRuntime.isPaused) "已暂停：${TaskRuntime.runningLabel}" else "执行中：${TaskRuntime.runningLabel}",
                        fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = {
                        scope.launch(Dispatchers.IO) { runCatching { Py.module().callAttr("toggle_pause_resume") } }
                    }) { Text(if (TaskRuntime.isPaused) "继续" else "暂停") }
                }
            }
            when (tab) {
                0 -> HomePage(
                    privilege = privilege,
                    vdReady = vdReady,
                    vdStatus = vdStatus,
                    vdError = vdError,
                    isRunning = TaskRuntime.isRunning,
                    preview = preview,
                    previewOn = previewOn,
                    logs = TaskRuntime.logs,
                    gameRegion = gameRegion,
                    controlMode = controlMode,
                    onTogglePreview = { previewOn = !previewOn },
                    onRequestPermission = {
                        if (ShizukuAccess.isBinderAvailable()) {
                            ShizukuAccess.requestPermission()
                            Toast.makeText(context, "请在 Shizuku 弹窗中允许授权", Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(context, "请先启动 Shizuku 服务", Toast.LENGTH_LONG).show()
                        }
                    },
                    onOpenShizuku = {
                        val intent = context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                        if (intent != null) context.startActivity(intent)
                        else Toast.makeText(context, "未安装 Shizuku", Toast.LENGTH_SHORT).show()
                    },
                    onStart = { startOneDragon() },
                    onStop = {
                        scope.launch(Dispatchers.IO) {
                            runCatching { Py.module().callAttr("stop_current") }
                        }
                    },
                    onRefreshStatus = {
                        scope.launch(Dispatchers.IO) {
                            val vd = runCatching { RootVirtualDisplayManager.pingFrameService() }.getOrNull()
                            withContext(Dispatchers.Main) {
                                vdReady = vd != null
                                vdStatus = vd ?: "未启动"
                            }
                        }
                    },
                    onOpenTasks = { tab = 1 },
                    onOpenSettings = { tab = 2 },
                )
                1 -> TasksPage(
                    apps = oneDragonApps,
                    standaloneApps = standaloneApps,
                    dailyApps = dailyApps,
                    isRunning = TaskRuntime.isRunning,
                    expandedStandalone = expandedStandalone,
                    onToggleStandalone = { expandedStandalone = !expandedStandalone },
                    onToggle = { appId, enabled ->
                        oneDragonApps = oneDragonApps.map { if (it.appId == appId) it.copy(enabled = enabled) else it }
                        workDir?.let { dir ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { Py.module().callAttr("set_one_dragon_app_enabled", dir, appId, enabled) }
                            }
                        }
                    },
                    onMoveUp = { appId ->
                        workDir?.let { dir ->
                            scope.launch(Dispatchers.IO) {
                                try {
                                    val res = Py.module().callAttr("move_one_dragon_app_up", dir, appId).toString()
                                    val arr = JSONArray(res)
                                    val list = buildList {
                                        for (i in 0 until arr.length()) {
                                            val o = arr.getJSONObject(i)
                                            add(OneDragonAppItem(o.getString("app_id"), o.getString("app_name"), o.getBoolean("enabled"), o.optInt("run_status", 0), o.optBoolean("has_settings", false)))
                                        }
                                    }
                                    withContext(Dispatchers.Main) { oneDragonApps = list }
                                } catch (t: Throwable) {
                                    withContext(Dispatchers.Main) { appendLog("[排序失败] ${t.message}") }
                                }
                            }
                        }
                    },
                    onOpenSettings = { item -> editingApp = item.appId to item.appName },
                    onRunApp = { item ->
                        ensureVirtualDisplayThen {
                            runTask(item.appName) { dir ->
                                runCatching {
                                    val pkg = gamePackageFor(gameRegion)
                                    val wl = RootVirtualDisplayManager.addToBatteryWhitelist(context.packageName, pkg)
                                    if (wl.isNotBlank()) appendLog("[白名单] $wl")
                                    if (GameAudioMute.isEnabled(context)) {
                                        val muteMsg = runCatching { GameAudioMute.mute(context, pkg) }.getOrDefault("")
                                        if (muteMsg.isNotBlank()) appendLog("[声音] $muteMsg")
                                    }
                                    RootVirtualDisplayManager.launchGame(pkg)
                                }
                                Py.module().callAttr("run_app", dir, item.appId, false).toString()
                            }
                        }
                    },
                )
                else -> SettingsPage(
                    workDir = workDir,
                    instances = instances,
                    gameRegion = gameRegion,
                    controlMode = controlMode,
                    gameSettings = gameSettings,
                    logs = TaskRuntime.logs,
                    muteGame = muteGame,
                    onMuteGameChange = {
                        GameAudioMute.setEnabled(context, it)
                        muteGame = it
                    },
                    onOpenRegion = { openRegionPicker = true },
                    onOpenControl = { openControlPicker = true },
                    onSelectInstance = { idx ->
                        workDir?.let { dir ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { Py.module().callAttr("update_settings", dir, JSONObject().put("instance_idx", idx).toString()) }
                                loadPython(dir)
                            }
                        }
                    },
                    onCreateInstance = {
                        workDir?.let { dir ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { Py.module().callAttr("update_settings", dir, JSONObject().put("create_instance", true).toString()) }
                                loadPython(dir)
                            }
                        }
                    },
                    onDeleteInstance = { idx ->
                        workDir?.let { dir ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { Py.module().callAttr("update_settings", dir, JSONObject().put("delete_instance_idx", idx).toString()) }
                                loadPython(dir)
                            }
                        }
                    },
                    onUpdateGameSetting = { key, valueJson ->
                        workDir?.let { dir ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { Py.module().callAttr("update_game_setting", dir, key, valueJson) }
                                loadPython(dir)
                            }
                        }
                    },
                    onLog = { appendLog(it) },
                    onClearLogs = { TaskRuntime.logs = "" },
                )
            }
        }
    }

    editingApp?.let { (appId, appName) ->
        val dir = workDir
        if (dir != null) {
            AppSettingsDialog(
                workDir = dir,
                appId = appId,
                appName = appName,
                onDismiss = { editingApp = null },
                onLog = { appendLog(it) }
            )
        }
    }
}

@Composable
private fun navColors() = NavigationBarItemDefaults.colors(
    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
    selectedTextColor = MaterialTheme.colorScheme.primary,
    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
)

/** 区服对应的游戏包名（含云游戏客户端）。 */
fun gamePackageFor(region: String): String = when (region) {
    "cn" -> "com.miHoYo.Nap"
    "cn_b" -> "com.miHoYo.Nap.bilibili"
    "cloud" -> "com.miHoYo.cloudgames.nap"
    "cloud_intl" -> "com.HoYoverse.cloudgames.nap"
    else -> "com.HoYoverse.Nap"
}

fun gameRegionLabel(region: String): String = when (region) {
    "cn" -> "官服（国服）"
    "cn_b" -> "B服"
    "cloud" -> "云·绝区零（官服云游戏）"
    "cloud_intl" -> "云·绝区零（国际服云游戏）"
    "asia" -> "亚服"
    "us" -> "美服"
    "eu" -> "欧服"
    "twhkmo" -> "港澳台服"
    else -> "国际服"
}

@Composable
private fun HomePage(
    privilege: PrivilegeState,
    vdReady: Boolean,
    vdStatus: String,
    vdError: String?,
    isRunning: Boolean,
    preview: Bitmap?,
    previewOn: Boolean,
    logs: String,
    gameRegion: String,
    controlMode: String,
    onTogglePreview: () -> Unit,
    onRequestPermission: () -> Unit,
    onOpenShizuku: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRefreshStatus: () -> Unit,
    onOpenTasks: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 标题栏：品牌名
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(scheme.primary),
                    contentAlignment = Alignment.Center,
                ) { Text("零", color = scheme.onPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp) }
                Spacer(Modifier.width(10.dp))
                Text("绝区零一条龙", style = MaterialTheme.typography.titleLarge)
            }

            // Hero 横幅（照三月七 Hero：渐变底 + 状态胶囊 + 大标题 + 副标题）
            Box(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge)
                    .background(Brush.linearGradient(listOf(scheme.primaryContainer, scheme.secondaryContainer)))
                    .padding(20.dp)
            ) {
                Column {
                    val (pillText, pillTone) = when {
                        isRunning -> "任务进行中" to Tone.ACTIVE
                        privilege == PrivilegeState.READY && vdReady -> "环境就绪" to Tone.SUCCESS
                        privilege == PrivilegeState.READY -> "Shizuku 已授权" to Tone.WARNING
                        privilege == PrivilegeState.CHECKING -> "检查中" to Tone.NEUTRAL
                        privilege == PrivilegeState.SHIZUKU_NOT_AUTHORIZED -> "待授权" to Tone.WARNING
                        else -> "需要 Shizuku" to Tone.ERROR
                    }
                    StatusPill(pillText, pillTone, indicator = when (pillTone) {
                        Tone.SUCCESS -> ZzzIcons.Check
                        Tone.ACTIVE -> ZzzIcons.Play
                        Tone.ERROR -> ZzzIcons.Warning
                        else -> null
                    })
                    Spacer(Modifier.height(10.dp))
                    Text(
                        when {
                            isRunning -> TaskRuntime.runningLabel.ifBlank { "正在执行" }
                            privilege == PrivilegeState.READY && vdReady -> "准备就绪"
                            privilege == PrivilegeState.READY -> "虚拟屏未启动"
                            privilege == PrivilegeState.SHIZUKU_NOT_AUTHORIZED -> "请授权 Shizuku"
                            privilege == PrivilegeState.NO_SHIZUKU -> "请先安装并启动 Shizuku"
                            else -> "正在检查环境…"
                        },
                        style = MaterialTheme.typography.headlineSmall,
                        color = scheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        when {
                            isRunning -> "在后台虚拟屏中自动操作，可随时看下面的实时画面"
                            privilege == PrivilegeState.READY && vdReady -> "点击开始即可自动完成一条龙日常"
                            privilege == PrivilegeState.READY -> "点开始时会自动创建虚拟屏并进入游戏"
                            privilege == PrivilegeState.SHIZUKU_NOT_AUTHORIZED -> "无需 Root，通过 Shizuku 创建后台虚拟屏"
                            privilege == PrivilegeState.NO_SHIZUKU -> "本应用用 Shizuku 免 Root 运行"
                            else -> "资源加载中，请稍候"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }

            // 权限/虚拟屏状态
            when (privilege) {
                PrivilegeState.READY -> if (!vdReady && vdError != null) {
                    Notice(
                        "上次启动失败：$vdError",
                        tone = Tone.ERROR,
                        icon = ZzzIcons.Warning,
                    )
                }
                PrivilegeState.SHIZUKU_NOT_AUTHORIZED -> PanelCard(padding = PaddingValues(16.dp)) {
                    Text("授权 Shizuku 后即可使用", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text("无需 Root：通过 Shizuku 创建后台虚拟屏并模拟操作。", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onRequestPermission) { Text("授权 Shizuku") }
                        OutlinedButton(onClick = onOpenShizuku) { Text("打开 Shizuku") }
                    }
                }
                PrivilegeState.NO_SHIZUKU -> PanelCard(padding = PaddingValues(16.dp)) {
                    Text("需要 Shizuku（免 Root 方案）", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text("请先安装并启动 Shizuku，然后回到这里授权。", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = onOpenShizuku) { Text("打开 Shizuku") }
                }
                else -> Unit
            }

            // 实时预览（只读：不接收点击，运行中也能看）
            if (preview != null) {
                PanelCard(padding = PaddingValues(0.dp)) {
                    SettingRow(
                        "实时画面",
                        icon = ZzzIcons.Display,
                        iconTone = Tone.ACTIVE,
                        summary = if (previewOn) "运行中只读预览，不会干扰操作" else "预览已关闭",
                        trailing = { Switch(checked = previewOn, onCheckedChange = { onTogglePreview() }) },
                    )
                    if (previewOn) {
                        Image(
                            bitmap = preview.asImageBitmap(),
                            contentDescription = "虚拟屏预览",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                                .background(Color.Black).padding(horizontal = 8.dp),
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }

            // 双卡：区服 / 控制方式
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(
                    Modifier.weight(1f).fillMaxHeight(),
                    icon = ZzzIcons.Cloud,
                    tone = Tone.ACTIVE,
                    label = "区服",
                    value = gameRegionLabel(gameRegion),
                    status = "点击切换",
                    onClick = onOpenSettings,
                )
                Tile(
                    Modifier.weight(1f).fillMaxHeight(),
                    icon = ZzzIcons.Gamepad,
                    tone = Tone.NEUTRAL,
                    label = "控制方式",
                    value = if (controlMode == "gamepad") "手柄模式" else "键鼠模式",
                    status = "点击切换",
                    onClick = onOpenSettings,
                )
            }

            // 运行中最新日志
            if (isRunning) {
                val lastLine = logs.trim().lines().lastOrNull()?.takeIf { it.isNotBlank() }
                if (lastLine != null) {
                    PanelCard(padding = PaddingValues(0.dp)) {
                        SettingRow(
                            "最新日志",
                            icon = ZzzIcons.Notifications,
                            iconTone = Tone.NEUTRAL,
                            summary = lastLine.take(140),
                            summaryMaxLines = 2,
                            onClick = onOpenSettings,
                        )
                    }
                }
            }

            // 提示
            if (!isRunning) {
                Notice(
                    if (gameRegion.startsWith("cloud")) {
                        "云游戏需要先安装「云·绝区零」客户端并完成登录，启动时可能排队。"
                    } else {
                        "首次启动游戏较慢，请耐心等待游戏进入主界面。"
                    },
                    tone = Tone.NEUTRAL,
                    icon = ZzzIcons.Info,
                )
            }
        }

        // 底部大按钮（照三月七 BigActionButton，固定在滚动区外）
        Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp)) {
            when {
                isRunning -> BigActionButton(
                    "停止任务", onStop, icon = ZzzIcons.Stop, style = ActionStyle.STOP,
                )
                privilege == PrivilegeState.CHECKING -> BigActionButton(
                    "开始一条龙", onStart, icon = ZzzIcons.Play, enabled = false, loading = true,
                )
                privilege == PrivilegeState.READY -> BigActionButton(
                    "开始一条龙", onStart, icon = ZzzIcons.Play,
                )
                privilege == PrivilegeState.SHIZUKU_NOT_AUTHORIZED -> BigActionButton(
                    "去授权", onRequestPermission, icon = ZzzIcons.Shield, style = ActionStyle.PLAIN,
                )
                else -> BigActionButton(
                    "打开 Shizuku", onOpenShizuku, icon = ZzzIcons.Shield, style = ActionStyle.PLAIN,
                )
            }
        }
    }
}

@Composable
private fun TasksPage(
    apps: List<OneDragonAppItem>,
    standaloneApps: List<SingleAppItem>,
    dailyApps: List<SingleAppItem>,
    isRunning: Boolean,
    expandedStandalone: Boolean,
    onToggleStandalone: () -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onMoveUp: (String) -> Unit,
    onOpenSettings: (OneDragonAppItem) -> Unit,
    onRunApp: (SingleAppItem) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        ScreenTitle("一条龙日常", subtitle = "已勾选 ${apps.count { it.enabled }}/${apps.size}")
        Spacer(Modifier.height(8.dp))
        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(apps, key = { it.appId }) { item ->
                PanelCard(padding = PaddingValues(0.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = item.enabled, onCheckedChange = { onToggle(item.appId, it) })
                        Column(Modifier.weight(1f)) {
                            Text(item.appName, style = MaterialTheme.typography.titleMedium)
                            when (item.runStatus) {
                                1 -> Text("今日已完成", style = MaterialTheme.typography.bodySmall, color = scheme.primary)
                                2 -> Text("今日失败", style = MaterialTheme.typography.bodySmall, color = scheme.error)
                            }
                        }
                        if (item.hasSettings) {
                            IconButton(onClick = { onOpenSettings(item) }) { Icon(ZzzIcons.Settings, null, Modifier.size(20.dp), tint = scheme.outline) }
                        }
                        IconButton(onClick = { onMoveUp(item.appId) }) {
                            Icon(ZzzIcons.ExpandMore, null, Modifier.size(20.dp), tint = scheme.outline)
                        }
                    }
                }
            }
            item {
                Spacer(Modifier.height(4.dp))
                ExpandableGroup(
                    title = "单独功能（高级）",
                    summary = "只运行某一个功能，不进一条龙流程",
                    icon = ZzzIcons.Tasks,
                    expanded = expandedStandalone,
                    onToggle = onToggleStandalone,
                ) {
                    val all = standaloneApps + dailyApps
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (all.isEmpty()) {
                            Text("没有可用功能", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                        }
                        all.forEach { item ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(item.appName, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                TextButton(enabled = !isRunning, onClick = { onRunApp(item) }) { Text("运行") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsPage(
    workDir: String?,
    instances: List<InstanceItem>,
    gameRegion: String,
    controlMode: String,
    gameSettings: JSONArray,
    logs: String,
    muteGame: Boolean,
    onMuteGameChange: (Boolean) -> Unit,
    onOpenRegion: () -> Unit,
    onOpenControl: () -> Unit,
    onSelectInstance: (Int) -> Unit,
    onCreateInstance: () -> Unit,
    onDeleteInstance: (Int) -> Unit,
    onUpdateGameSetting: (String, String) -> Unit,
    onLog: (String) -> Unit,
    onClearLogs: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var sub by remember { mutableIntStateOf(0) }
    var showGameKeys by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        // 标题 + 分段选择固定在顶部，不随内容滚动
        Column(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ScreenTitle("设置")
            Segmented(
                options = listOf(0 to "账号", 1 to "资源", 2 to "日志"),
                selected = sub,
                onSelect = { sub = it },
            )
        }
        when (sub) {
            // 资源页内部自带 LazyColumn，不能再套 verticalScroll，否则高度约束无限大会崩溃
            1 -> Box(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                ResourceManagementPage(workDirPath = workDir, onLog = onLog)
            }
            else -> Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (sub == 0) {
                    PanelCard(padding = PaddingValues(0.dp)) {
                        SettingRow(
                            "游戏区服",
                            icon = ZzzIcons.Cloud,
                            iconTone = Tone.ACTIVE,
                            value = gameRegionLabel(gameRegion),
                            onClick = onOpenRegion,
                        )
                        RowDivider()
                        SettingRow(
                            "控制方式",
                            icon = ZzzIcons.Gamepad,
                            value = if (controlMode == "gamepad") "手柄模式" else "键鼠模式",
                            onClick = onOpenControl,
                        )
                        RowDivider()
                        SwitchRow(
                            title = "运行时静音游戏",
                            checked = muteGame,
                            onChange = onMuteGameChange,
                            summary = "只静音游戏，不影响其他应用，任务结束自动恢复",
                            icon = ZzzIcons.Info,
                        )
                        RowDivider()
                        SettingRow(
                            "游戏按键设置",
                            icon = ZzzIcons.Tasks,
                            iconTone = Tone.NEUTRAL,
                            summary = "共 ${gameSettings.length()} 项",
                            onClick = { showGameKeys = true },
                        )
                    }
                    SectionLabel("账号实例（${instances.size}）")
                    PanelCard(padding = PaddingValues(0.dp)) {
                        instances.forEachIndexed { i, inst ->
                            if (i > 0) RowDivider()
                            SettingRow(
                                "${inst.idx}: ${inst.name}",
                                icon = ZzzIcons.Person,
                                iconTone = if (inst.active) Tone.ACTIVE else Tone.NEUTRAL,
                                summary = if (inst.active) "当前使用" else "点击切换",
                                onClick = { onSelectInstance(inst.idx) },
                                trailing = if (instances.size > 1) {
                                    { TextButton(onClick = { onDeleteInstance(inst.idx) }) { Text("删除", color = scheme.error) } }
                                } else null,
                            )
                        }
                        RowDivider()
                        SettingRow(
                            "新增实例",
                            icon = ZzzIcons.Play,
                            iconTone = Tone.NEUTRAL,
                            onClick = onCreateInstance,
                        )
                    }
                    val lastLine = logs.trim().lines().lastOrNull()?.takeIf { it.isNotBlank() }
                    if (lastLine != null) {
                        Notice("最新日志：${lastLine.take(140)}", tone = Tone.NEUTRAL, icon = ZzzIcons.Info)
                    }
                } else {
                    PanelCard(padding = PaddingValues(0.dp)) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("运行日志", style = MaterialTheme.typography.titleMedium)
                            TextButton(onClick = onClearLogs) { Text("清空") }
                        }
                        RowDivider()
                        Text(
                            text = logs.ifBlank { "暂无日志" },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                        )
                    }
                }
            }
        }
    }
    if (showGameKeys) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { showGameKeys = false }) {
            PanelCard(modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("游戏按键设置", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { showGameKeys = false }) { Text("关闭") }
                }
                RowDivider()
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (i in 0 until gameSettings.length()) {
                        val gs = gameSettings.getJSONObject(i)
                        val k = gs.getString("key")
                        FieldEditorRow(
                            key = k,
                            label = gs.optString("label", k),
                            type = gs.getString("type"),
                            value = gs.get("value"),
                            choices = JSONArray(),
                            onSave = { jv -> onUpdateGameSetting(k, jv) }
                        )
                    }
                }
            }
        }
    }
}

/** 区服选择页（照三月七二级页：返回 + 列表）。 */
@Composable
private fun RegionPickerPage(current: String, onBack: () -> Unit, onSelect: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(ZzzIcons.ArrowBack, "返回") }
            Text("游戏区服", style = MaterialTheme.typography.titleLarge)
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionLabel("官服与渠道服")
            PanelCard(padding = PaddingValues(0.dp)) {
                listOf("cn" to "官服（国服）", "cn_b" to "B服").forEachIndexed { i, (code, label) ->
                    if (i > 0) RowDivider()
                    SettingRow(
                        label,
                        icon = if (code == "cn") ZzzIcons.Cloud else ZzzIcons.Link,
                        iconTone = if (current == code) Tone.ACTIVE else Tone.NEUTRAL,
                        summary = if (current == code) "当前选择" else null,
                        onClick = { onSelect(code) },
                        trailing = if (current == code) { { Icon(ZzzIcons.Check, null, tint = scheme.primary) } } else null,
                    )
                }
            }
            SectionLabel("云游戏（不用下本体，在线玩）")
            PanelCard(padding = PaddingValues(0.dp)) {
                listOf("cloud" to "云·绝区零（官服云游戏）", "cloud_intl" to "云·绝区零（国际服云游戏）").forEachIndexed { i, (code, label) ->
                    if (i > 0) RowDivider()
                    SettingRow(
                        label,
                        icon = ZzzIcons.Cloud,
                        iconTone = if (current == code) Tone.ACTIVE else Tone.NEUTRAL,
                        summary = if (current == code) "当前选择" else "需已安装对应云游戏客户端",
                        onClick = { onSelect(code) },
                        trailing = if (current == code) { { Icon(ZzzIcons.Check, null, tint = scheme.primary) } } else null,
                    )
                }
            }
            SectionLabel("国际服")
            PanelCard(padding = PaddingValues(0.dp)) {
                listOf(
                    "asia" to "亚服", "us" to "美服", "eu" to "欧服", "twhkmo" to "港澳台服",
                ).forEachIndexed { i, (code, label) ->
                    if (i > 0) RowDivider()
                    SettingRow(
                        label,
                        icon = ZzzIcons.Cloud,
                        iconTone = if (current == code) Tone.ACTIVE else Tone.NEUTRAL,
                        summary = if (current == code) "当前选择" else null,
                        onClick = { onSelect(code) },
                        trailing = if (current == code) { { Icon(ZzzIcons.Check, null, tint = scheme.primary) } } else null,
                    )
                }
            }
        }
    }
}

/** 控制方式选择页。 */
@Composable
private fun ControlPickerPage(current: String, onBack: () -> Unit, onSelect: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(ZzzIcons.ArrowBack, "返回") }
            Text("控制方式", style = MaterialTheme.typography.titleLarge)
        }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PanelCard(padding = PaddingValues(0.dp)) {
                listOf(
                    "gamepad" to "手柄模式（推荐）" to "用虚拟手柄发送按键，游戏内更稳",
                    "socket" to "键鼠模式" to "用触摸模拟键鼠，部分机型可能不支持",
                ).forEachIndexed { i, (pair, desc) ->
                    val (code, label) = pair
                    if (i > 0) RowDivider()
                    SettingRow(
                        label,
                        icon = ZzzIcons.Gamepad,
                        iconTone = if (current == code) Tone.ACTIVE else Tone.NEUTRAL,
                        summary = desc,
                        onClick = { onSelect(code) },
                        trailing = if (current == code) { { Icon(ZzzIcons.Check, null, tint = scheme.primary) } } else null,
                    )
                }
            }
        }
    }
}
