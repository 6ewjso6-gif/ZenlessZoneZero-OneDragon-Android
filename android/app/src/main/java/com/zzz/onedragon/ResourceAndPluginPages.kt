package com.zzz.onedragon

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@Composable
fun ResourceManagementPage(
    workDirPath: String?,
    onLog: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var stateObj by remember { mutableStateOf<JSONObject?>(null) }
    var loading by remember { mutableStateOf(false) }
    var downloadingKey by remember { mutableStateOf<String?>(null) }
    var proxyInput by remember { mutableStateOf("") }

    fun reload() {
        val dir = workDirPath ?: return
        scope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { loading = true }
            try {
                val res = Python.getInstance().getModule("zzz_od.android_entry")
                    .callAttr("get_resource_state", dir).toString()
                val obj = JSONObject(res)
                val env = obj.getJSONObject("env")
                val pt = env.optString("proxy_type", "none")
                val addr = if (pt == "personal") env.optString("personal_proxy", "") else env.optString("gh_proxy_url", "")
                withContext(Dispatchers.Main) {
                    stateObj = obj
                    proxyInput = addr
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) { onLog("[资源管理错误] ${t.message}") }
            } finally {
                withContext(Dispatchers.Main) { loading = false }
            }
        }
    }

    fun updateSetting(payload: JSONObject) {
        val dir = workDirPath ?: return
        scope.launch(Dispatchers.IO) {
            try {
                val res = Python.getInstance().getModule("zzz_od.android_entry")
                    .callAttr("update_resource_setting", dir, payload.toString()).toString()
                val obj = JSONObject(res)
                val env = obj.getJSONObject("env")
                val pt = env.optString("proxy_type", "none")
                val addr = if (pt == "personal") env.optString("personal_proxy", "") else env.optString("gh_proxy_url", "")
                withContext(Dispatchers.Main) {
                    stateObj = obj
                    proxyInput = addr
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) { onLog("[资源设置错误] ${t.message}") }
            }
        }
    }

    LaunchedEffect(workDirPath) { reload() }

    val obj = stateObj
    if (obj == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (loading) CircularProgressIndicator() else Text("载入资源资讯中…")
        }
        return
    }

    val env = obj.getJSONObject("env")
    val sourceOpts = env.optJSONArray("resource_source_options") ?: JSONArray()
    val curSource = env.optString("resource_source", "auto")
    val proxyType = env.optString("proxy_type", "none")
    val noConfirm = env.optBoolean("resource_download_no_confirm", false)
    val modelsArr = obj.getJSONArray("models")
    val modelItems = remember(modelsArr) {
        (0 until modelsArr.length()).map { modelsArr.getJSONObject(it) }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("下载与代理设置", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        TextButton(onClick = { reload() }) { Text("重新整理") }
                    }
                    Text("资源下载源", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (i in 0 until sourceOpts.length()) {
                            val opt = sourceOpts.getJSONObject(i)
                            val v = opt.getString("value")
                            FilterChip(
                                selected = curSource == v,
                                onClick = { updateSetting(JSONObject().put("resource_source", v)) },
                                label = { Text(opt.getString("label"), fontSize = 12.sp) }
                            )
                        }
                    }
                    Text("网络代理", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("none" to "无代理", "ghproxy" to "免费 GHProxy", "personal" to "个人代理").forEach { (v, lbl) ->
                            FilterChip(
                                selected = proxyType == v,
                                onClick = { updateSetting(JSONObject().put("proxy_type", v)) },
                                label = { Text(lbl, fontSize = 12.sp) }
                            )
                        }
                    }
                    if (proxyType == "personal" || proxyType == "ghproxy") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = proxyInput,
                                onValueChange = { proxyInput = it },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                label = { Text(if (proxyType == "personal") "个人代理 URL" else "GHProxy URL") }
                            )
                            Button(onClick = {
                                val key = if (proxyType == "personal") "personal_proxy" else "gh_proxy_url"
                                updateSetting(JSONObject().put(key, proxyInput.trim()))
                                onLog("[资源管理] 已储存代理地址")
                            }) { Text("储存") }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("自动下载缺失模型不弹窗", fontSize = 13.sp)
                        Switch(
                            checked = noConfirm,
                            onCheckedChange = { updateSetting(JSONObject().put("resource_download_no_confirm", it)) }
                        )
                    }
                }
            }
        }

        items(modelItems, key = { it.getString("config_key") }) { m ->
            val key = m.getString("config_key")
            val name = m.getString("display_name")
            val cur = m.getString("current")
            val installed = m.getBoolean("installed")
            val hasGpu = m.getBoolean("has_gpu")
            val gpuKey = m.optString("gpu_config_key", "")
            val useGpu = m.optBoolean("use_gpu", false)
            val opts = m.getJSONArray("options")
            var expanded by remember { mutableStateOf(false) }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(key, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(
                            text = if (installed) "✔ 已就绪" else "⚠ 缺失",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (installed) Color(0xFF4FC3F7) else Color(0xFFFFB74D)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                onClick = { expanded = true }
                            ) {
                                Text(
                                    text = "版本：$cur",
                                    fontSize = 11.sp,
                                    lineHeight = 14.sp,
                                    maxLines = 2
                                )
                            }
                            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                for (i in 0 until opts.length()) {
                                    val optVal = opts.getString(i)
                                    DropdownMenuItem(
                                        text = { Text(optVal) },
                                        onClick = {
                                            expanded = false
                                            val payload = if (key == "ocr") {
                                                JSONObject().put("ocr", optVal)
                                            } else {
                                                JSONObject().put("model_key", key).put("model_value", optVal)
                                            }
                                            updateSetting(payload)
                                        }
                                    )
                                }
                            }
                        }

                        Button(
                            enabled = downloadingKey == null,
                            onClick = {
                                val dir = workDirPath ?: return@Button
                                downloadingKey = key
                                onLog("[资源管理] 开始下载 $name ($cur)…")
                                scope.launch(Dispatchers.IO) {
                                    try {
                                        val res = JSONObject(
                                            Python.getInstance().getModule("zzz_od.android_entry")
                                                .callAttr("download_resource_model", dir, key).toString()
                                        )
                                        withContext(Dispatchers.Main) {
                                            onLog("[资源管理] ${res.optString("message")}")
                                        }
                                        reload()
                                    } catch (t: Throwable) {
                                        withContext(Dispatchers.Main) { onLog("[资源下载错误] ${t.message}") }
                                    } finally {
                                        withContext(Dispatchers.Main) { downloadingKey = null }
                                    }
                                }
                            }
                        ) {
                            Text(
                                if (downloadingKey == key) "下载中…"
                                else if (installed) "重新下载" else "下载"
                            )
                        }
                    }

                    if (hasGpu && gpuKey.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("GPU 加速 ($gpuKey)", fontSize = 12.sp)
                            Switch(
                                checked = useGpu,
                                onCheckedChange = { v ->
                                    val payload = if (key == "ocr") {
                                        JSONObject().put("ocr_use_gpu", v)
                                    } else {
                                        JSONObject().put("gpu_key", gpuKey).put("gpu_value", v)
                                    }
                                    updateSetting(payload)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
