package com.zzz.onedragon

import android.graphics.Bitmap
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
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
    var expandedAdvanced by remember { mutableStateOf(false) }
    var expandedStandalone by remember { mutableStateOf(false) }
    var expandedLogs by remember { mutableStateOf(false) }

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

    // 轮询 Shizuku 状态与设备服务状态
    LaunchedEffect(Unit) {
        while (true) {
            refreshPrivilege()
            val vd = withContext(Dispatchers.IO) { RootVirtualDisplayManager.pingFrameService() }
            vdReady = vd != null
            vdStatus = vd ?: "未启动"
            delay(1500)
        }
    }

    // 预览画面轮询
    LaunchedEffect(tab, previewOn, vdReady) {
        if (tab != 0 || !previewOn || !vdReady) return@LaunchedEffect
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
            delay(700)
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
            val ping = RootVirtualDisplayManager.pingFrameService()
            if (ping != null) {
                withContext(Dispatchers.Main) { vdReady = true; after() }
                return@launch
            }
            val res = RootVirtualDisplayManager.startService(context)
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
                RootVirtualDisplayManager.launchGame(pkg)
                Py.module().callAttr("run_one_dragon", dir).toString()
            }
        }
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Text("🏠", fontSize = 18.sp) }, label = { Text("首页", maxLines = 1) })
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 }, icon = { Text("📋", fontSize = 18.sp) }, label = { Text("任务", maxLines = 1) })
                NavigationBarItem(selected = tab == 2, onClick = { tab = 2 }, icon = { Text("⚙️", fontSize = 18.sp) }, label = { Text("设置", maxLines = 1) })
            }
        }
    ) { inner ->
        Column(modifier = Modifier.fillMaxSize().padding(inner)) {
            if (TaskRuntime.isRunning) {
                Row(
                    modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        if (TaskRuntime.isPaused) "已暂停：${TaskRuntime.runningLabel}" else "执行中：${TaskRuntime.runningLabel}",
                        fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        onClick = {
                            scope.launch(Dispatchers.IO) {
                                runCatching { Py.module().callAttr("toggle_pause_resume") }
                            }
                        }
                    ) { Text(if (TaskRuntime.isPaused) "继续" else "暂停", fontSize = 12.sp) }
                    Button(
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        onClick = {
                            scope.launch(Dispatchers.IO) {
                                runCatching { Py.module().callAttr("stop_current") }
                            }
                        }
                    ) { Text("停止", fontSize = 12.sp) }
                }
            }
            when (tab) {
                0 -> HomeTab(
                    privilege = privilege,
                    vdReady = vdReady,
                    vdStatus = vdStatus,
                    vdError = vdError,
                    isRunning = TaskRuntime.isRunning,
                    preview = preview,
                    previewOn = previewOn,
                    onTogglePreview = { previewOn = !previewOn },
                    onTapPreview = { x, y ->
                        scope.launch(Dispatchers.IO) { RootVirtualDisplayManager.sendClick(x, y) }
                    },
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
                    onStartVirtualDisplay = { ensureVirtualDisplayThen { } },
                    onStop = {
                        scope.launch(Dispatchers.IO) {
                            runCatching { Py.module().callAttr("stop_current") }
                            RootVirtualDisplayManager.stopService()
                            withContext(Dispatchers.Main) { vdReady = false; vdStatus = "已停止" }
                        }
                    },
                    advanced = expandedAdvanced,
                    onToggleAdvanced = { expandedAdvanced = !expandedAdvanced },
                    gameRegion = gameRegion,
                    onSelectRegion = { region ->
                        gameRegion = region
                        workDir?.let { dir ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { Py.module().callAttr("update_settings", dir, JSONObject().put("game_region", region).toString()) }
                            }
                        }
                    },
                    controlMode = controlMode,
                    onSelectControlMode = { mode ->
                        controlMode = mode
                        workDir?.let { dir ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { Py.module().callAttr("update_settings", dir, JSONObject().put("control_mode", mode).toString()) }
                            }
                        }
                    },
                    logs = TaskRuntime.logs,
                    logsExpanded = expandedLogs,
                    onToggleLogs = { expandedLogs = !expandedLogs },
                    onClearLogs = { TaskRuntime.logs = "" },
                )
                1 -> TasksTab(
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
                                RootVirtualDisplayManager.launchGame(gamePackageFor(gameRegion))
                                Py.module().callAttr("run_app", dir, item.appId, false).toString()
                            }
                        }
                    },
                )
                else -> SettingsTab(
                    workDir = workDir,
                    instances = instances,
                    gameSettings = gameSettings,
                    logs = TaskRuntime.logs,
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
                    onRefresh = { workDir?.let { dir -> scope.launch(Dispatchers.IO) { runCatching { loadPython(dir) } } } },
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

private fun gamePackageFor(region: String): String = when (region) {
    "cn" -> "com.miHoYo.Nap"
    "cn_b" -> "com.miHoYo.Nap.bilibili"
    else -> "com.HoYoverse.Nap"
}

@Composable
private fun HomeTab(
    privilege: PrivilegeState,
    vdReady: Boolean,
    vdStatus: String,
    vdError: String?,
    isRunning: Boolean,
    preview: Bitmap?,
    previewOn: Boolean,
    onTogglePreview: () -> Unit,
    onTapPreview: (Int, Int) -> Unit,
    onRequestPermission: () -> Unit,
    onOpenShizuku: () -> Unit,
    onStart: () -> Unit,
    onStartVirtualDisplay: () -> Unit,
    onStop: () -> Unit,
    advanced: Boolean,
    onToggleAdvanced: () -> Unit,
    gameRegion: String,
    onSelectRegion: (String) -> Unit,
    controlMode: String,
    onSelectControlMode: (String) -> Unit,
    logs: String,
    logsExpanded: Boolean,
    onToggleLogs: () -> Unit,
    onClearLogs: () -> Unit,
) {
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 品牌头
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(44.dp).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) { Text("零", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 22.sp) }
            Spacer(Modifier.width(10.dp))
            Column {
                Text("绝区零一条龙", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("自动战斗 · 日常清理 · 空洞作战", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // 权限状态卡（三月七式）
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = when (privilege) {
                    PrivilegeState.READY -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.surfaceContainerHigh
                }
            )
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when (privilege) {
                    PrivilegeState.READY -> {
                        Text(if (vdReady) "✅ 虚拟屏已就绪" else "Shizuku 已授权", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(
                            if (vdReady) "虚拟屏状态：$vdStatus" else "点下方按钮创建虚拟屏。",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (!vdReady && vdError != null) {
                            Text(
                                "上次启动失败：$vdError",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.error,
                                maxLines = 6,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    PrivilegeState.SHIZUKU_NOT_AUTHORIZED -> {
                        Text("授权 Shizuku 后即可使用", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("无需 Root：通过 Shizuku 创建后台虚拟屏并模拟操作。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onRequestPermission) { Text("授权 Shizuku") }
                            OutlinedButton(onClick = onOpenShizuku) { Text("打开 Shizuku") }
                        }
                    }
                    PrivilegeState.NO_SHIZUKU -> {
                        Text("需要 Shizuku（免 Root 方案）", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("本应用通过 Shizuku 提权，不需要 Root。请先安装并启动 Shizuku。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onOpenShizuku) { Text("打开 Shizuku") }
                            OutlinedButton(onClick = onToggleAdvanced) { Text("查看状态") }
                        }
                    }
                    PrivilegeState.CHECKING -> {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("正在检查 Shizuku 状态…", fontSize = 14.sp)
                        }
                    }
                }
            }
        }

        // 预览
        if (preview != null) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("实时画面", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Switch(checked = previewOn, onCheckedChange = { onTogglePreview() })
            }
            Image(
                bitmap = preview.asImageBitmap(),
                contentDescription = "虚拟屏预览",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color.Black, RoundedCornerShape(12.dp))
                    .onSizeChanged { boxSize = it }
                    .pointerInput(boxSize) {
                        detectTapGestures { offset ->
                            if (boxSize.width > 0 && boxSize.height > 0) {
                                val x = (offset.x / boxSize.width * 1920f).toInt().coerceIn(0, 1919)
                                val y = (offset.y / boxSize.height * 1080f).toInt().coerceIn(0, 1079)
                                onTapPreview(x, y)
                            }
                        }
                    }
            )
        }

        // 虚拟屏准备（未就绪时提供一键入口，只起虚拟屏不开游戏）
        if (privilege == PrivilegeState.READY && !vdReady && !isRunning) {
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = onStartVirtualDisplay
            ) { Text("启动虚拟屏") }
        }

        // 主按钮
        if (isRunning) {
            Button(
                modifier = Modifier.fillMaxWidth().height(52.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                onClick = onStop
            ) { Text("停止任务", fontSize = 16.sp) }
        } else {
            Button(
                modifier = Modifier.fillMaxWidth().height(52.dp),
                onClick = onStart
            ) { Text("开始一条龙", fontSize = 16.sp, fontWeight = FontWeight.Bold) }
        }
        // 运行中或刚结束：显示最新一行日志摘要
        val lastLine = logs.trim().lines().lastOrNull()?.takeIf { it.isNotBlank() }
        if (lastLine != null && (isRunning || logsExpanded.not())) {
            Text(
                "最新：" + lastLine.take(120),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        // 高级（默认折叠）
        Row(
            modifier = Modifier.fillMaxWidth().clickable { onToggleAdvanced() },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("高级设置", fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(if (advanced) "收起 ▲" else "展开 ▼", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }
        if (advanced) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("服务器", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("cn" to "国服", "cn_b" to "B服", "asia" to "国际服").forEach { (code, label) ->
                            FilterChip(selected = gameRegion == code, onClick = { onSelectRegion(code) }, label = { Text(label) })
                        }
                    }
                    Text("控制方式", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("gamepad" to "手柄模式", "socket" to "键鼠模式").forEach { (code, label) ->
                            FilterChip(selected = controlMode == code, onClick = { onSelectControlMode(code) }, label = { Text(label) })
                        }
                    }
                }
            }
        }

        // 日志（折叠）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("运行日志", fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Row {
                TextButton(onClick = onToggleLogs) { Text(if (logsExpanded) "收起" else "展开") }
                TextButton(onClick = onClearLogs) { Text("清空") }
            }
        }
        if (logsExpanded) {
            val st = rememberScrollState()
            LaunchedEffect(logs) { st.animateScrollTo(st.maxValue) }
            Text(
                text = logs,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                modifier = Modifier.fillMaxWidth().height(200.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(12.dp)).padding(8.dp).verticalScroll(st)
            )
        }
    }
}

@Composable
private fun TasksTab(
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
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("一条龙日常（已勾选 ${apps.count { it.enabled }}/${apps.size}）", fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(apps, key = { it.appId }) { item ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = item.enabled, onCheckedChange = { onToggle(item.appId, it) })
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.appName, fontSize = 14.sp)
                            if (item.runStatus == 1) Text("今日已完成", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                            else if (item.runStatus == 2) Text("今日失败", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                        }
                        if (item.hasSettings) {
                            IconButton(onClick = { onOpenSettings(item) }) { Text("⚙") }
                        }
                        IconButton(onClick = { onMoveUp(item.appId) }) { Text("↑") }
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().clickable { onToggleStandalone() },
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("单独功能（高级）", fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(if (expandedStandalone) "收起 ▲" else "展开 ▼", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }
        if (expandedStandalone) {
            LazyColumn(modifier = Modifier.height(220.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val all = standaloneApps + dailyApps
                items(all, key = { it.appId }) { item ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) { Text(item.appName, fontSize = 13.sp) }
                        FilledTonalButton(enabled = !isRunning, onClick = { onRunApp(item) }) { Text("运行", fontSize = 12.sp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTab(
    workDir: String?,
    instances: List<InstanceItem>,
    gameSettings: JSONArray,
    logs: String,
    onSelectInstance: (Int) -> Unit,
    onCreateInstance: () -> Unit,
    onDeleteInstance: (Int) -> Unit,
    onUpdateGameSetting: (String, String) -> Unit,
    onRefresh: () -> Unit,
    onLog: (String) -> Unit,
    onClearLogs: () -> Unit,
) {
    var sub by remember { mutableIntStateOf(0) }
    var showGameKeys by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TabRow(selectedTabIndex = sub) {
            listOf("账号", "资源", "插件", "日志").forEachIndexed { idx, t ->
                Tab(selected = sub == idx, onClick = { sub = idx }, text = { Text(t, fontSize = 12.sp) })
            }
        }
        when (sub) {
            0 -> Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("账号实例（${instances.size}）", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            TextButton(onClick = onCreateInstance) { Text("+ 新增") }
                        }
                        instances.forEach { inst ->
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(selected = inst.active, onClick = { onSelectInstance(inst.idx) }, label = { Text("${inst.idx}: ${inst.name}") }, modifier = Modifier.weight(1f))
                                if (instances.size > 1) {
                                    TextButton(onClick = { onDeleteInstance(inst.idx) }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("删除") }
                                }
                            }
                        }
                        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { showGameKeys = true }) {
                            Text("游戏按键设置（${gameSettings.length()}）")
                        }
                    }
                }
            }
            1 -> Box(modifier = Modifier.fillMaxSize()) { ResourceManagementPage(workDirPath = workDir, onLog = onLog) }
            2 -> Box(modifier = Modifier.fillMaxSize()) { PluginManagementPage(workDirPath = workDir, onLog = onLog, onPluginsChanged = onRefresh) }
            else -> Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("运行日志", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    TextButton(onClick = onClearLogs) { Text("清空") }
                }
                Text(
                    text = logs,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(12.dp)).padding(8.dp).verticalScroll(rememberScrollState())
                )
            }
        }
        if (showGameKeys) {
            androidx.compose.ui.window.Dialog(onDismissRequest = { showGameKeys = false }) {
                Card(modifier = Modifier.fillMaxWidth().height(480.dp)) {
                    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("游戏按键设置", fontWeight = FontWeight.Medium)
                            TextButton(onClick = { showGameKeys = false }) { Text("关闭") }
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                        Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
    }
}
