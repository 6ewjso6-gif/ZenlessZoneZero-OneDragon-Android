# 绝区零一条龙 Android（Shizuku 免 Root 版）改造说明

本仓库是 `pokemc32ryan/ZenlessZoneZero-OneDragon-Android` 的 fork，在此基础上按需求做了改造：
简体中文、三月七小助手同款风格、开箱即用、通过 Shizuku 免 Root 运行、无用功能折叠、内置识别模型。

## 已完成的改动

1. **Shizuku 免 Root 启动虚拟屏**（`ShizukuAccess.kt`、`RootVirtualDisplayManager.kt`）
   - 通过 Shizuku 的 `newProcess` 以 shell 身份执行 `app_process`，不再依赖 Root。
   - 设备端服务加 `ShellContext` / `SystemContext`，伪装成 `com.android.shell` 身份调用
     `DisplayManager.createVirtualDisplay`、`InputManager.injectInputEvent`，解决无 Root 下的
     `packageName must match the owner uid` 限制。
   - 启动方式：Shizuku 优先，未授权且仍有 Root 时回退 Root（兼容旧环境）。
   - 首次启动自动请求 Shizuku 授权；Binder 到达后重新检查。

2. **简体中文界面 + 三月七风格**
   - 全量 Kotlin / Python 源文件由繁体转换为简体，统一大陆用语（设置/屏幕/导入/文件等）。
   - 新增粉色主题（`Theme.kt`），首页参考三月七小助手的卡片式布局：
     权限状态卡、实时画面预览、主按钮、折叠的高级设置、折叠日志。

3. **开箱即用**
   - 首页只有「开始一条龙」主按钮；高级设置、单独功能默认折叠（点「展开」才显示）。
   - 开始前自动确保虚拟屏运行并拉起游戏，再执行一条龙日常。
   - 内置 OCR 模型（ppocrv6）与 3 个 YOLO 模型（闪光识别、空洞格子、迷失之地），
     随 APK 打包，无需首次联网下载。

4. **无用功能折叠**
   - 底部只保留「首页 / 任务 / 设置」三个标签页。
   - 日常任务勾选保留在「任务」；单独功能（自动战斗、委托助手等）收进「单独功能（高级）」折叠项。
   - 资源管理、插件、日志收在「设置」的二级标签里。

5. **其它修复**
   - 区服枚举对齐（cn / cn_b / asia 等）与游戏包名映射。
   - OCR 识别关键字保留繁体变体（游戏界面可能是繁体）。
   - 资源加载前不轮询日志，避免初始化前报错。

## 构建

- 推送到 `main` 后由 GitHub Actions 的 `Android APK Build` 工作流构建 Debug APK。
- 本地修改期间 GitHub 网络中断，已写脚本在恢复后自动推送、构建并发布 Release。

## 使用前提

- 手机安装并启动 **Shizuku**（13+），在应用内授权。
- 将 APK 安装到 arm64-v8a 设备（minSdk 29 / Android 10+）。
- 首次点击「开始一条龙」会自动创建虚拟屏、启动游戏；如只需虚拟屏可点「启动虚拟屏」。

## 已知限制

- 虚拟屏、输入注入依赖 `app_process` 与系统隐藏 API，ROM 差异较大，部分设备可能失败。
- 游戏模式默认手柄（uinput），部分流程仍使用触控；自动战斗全部流程依赖 `ios_gamepad` 资源档。
- 尚未在真机上完整跑通全部日常任务（用户设备锁屏期间只做了静态验证与设备端服务实测）。
