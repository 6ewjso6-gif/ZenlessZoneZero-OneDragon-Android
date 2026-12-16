package com.zzz.onedragon

import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku

/**
 * 通过 Shizuku 以 shell 身份运行设备端服务（无需 Root）。
 * 使用 Shizuku API 13 的远程进程接口，把 app_process 起的虚拟屏服务放到独立进程。
 */
object ShizukuAccess {
    const val PERMISSION_REQUEST_CODE = 1802

    fun isBinderAvailable(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun isVersionSupported(): Boolean = runCatching { Shizuku.getVersion() >= 13 }.getOrDefault(false)

    fun isAuthorized(): Boolean = runCatching {
        isBinderAvailable() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun isReady(): Boolean = isBinderAvailable() && isVersionSupported() && isAuthorized()

    fun requestPermission() {
        runCatching { Shizuku.requestPermission(PERMISSION_REQUEST_CODE) }
    }

    private val listenerHolder = java.util.concurrent.CopyOnWriteArrayList<Shizuku.OnRequestPermissionResultListener>()

    fun addPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) {
        if (listenerHolder.isEmpty()) {
            runCatching { Shizuku.addRequestPermissionResultListener { code, result ->
                listenerHolder.forEach { it.onRequestPermissionResult(code, result) }
            } }
        }
        listenerHolder.add(listener)
    }

    fun removePermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) {
        listenerHolder.remove(listener)
        if (listenerHolder.isEmpty()) {
            runCatching { Shizuku.removeRequestPermissionResultListener { _, _ -> } }
        }
    }

    fun newProcess(argv: Array<String>, env: Array<String>? = null, cwd: String? = null): ShizukuProcess {
        if (!isReady()) throw IllegalStateException("Shizuku 未授权或版本过低")
        val service = IShizukuService.Stub.asInterface(Shizuku.getBinder())
            ?: throw IllegalStateException("Shizuku 服务不可用")
        val remote = service.newProcess(argv, env, cwd)
            ?: throw IllegalStateException("Shizuku 未能创建进程")
        return ShizukuProcess(remote)
    }
}

class ShizukuProcess(private val remote: IRemoteProcess) : Closeable {
    val stdin: OutputStream = ParcelFileDescriptor.AutoCloseOutputStream(remote.outputStream)
    val stdout: InputStream = ParcelFileDescriptor.AutoCloseInputStream(remote.inputStream)
    val stderr: InputStream = ParcelFileDescriptor.AutoCloseInputStream(remote.errorStream)

    fun waitFor(): Int = remote.waitFor()

    fun destroy() {
        runCatching { remote.destroy() }
    }

    override fun close() {
        runCatching { stdin.close() }
        runCatching { stdout.close() }
        runCatching { stderr.close() }
        destroy()
    }
}
