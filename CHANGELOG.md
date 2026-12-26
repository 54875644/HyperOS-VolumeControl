# 更新日志

本项目的版本遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

## v1.0.0 — 2026-12-27

首个正式版本。

### 新增

- 在系统音量面板三点菜单中提供 HyperOS 卡片风格的新版音量面板，支持浅色 / 深色模式。
- 第一页固定展示媒体、通话、铃声、闹钟四路系统音量；前台正在播放的应用排在媒体音量之后，其他正在播放的应用分页展示在第二页及以后。
- 调用系统 `AudioManager` 原生应用级音量接口（`getActivePlaybackConfigurations` / `getPlayerVolume` / `setPlayerVolume`），按包名记忆应用音量。
- 在小音量面板三点按钮正下方新增媒体音量锁定按钮：支持 0% 锁定，锁定后屏蔽主面板与新版面板的媒体滑块，物理音量键仍可呼出面板但不改变媒体音量，再次点击解除锁定。
- 模块 App 提供“启用音量面板增强”和“锁定当前媒体音量”开关、SystemUI / `system_server` 连接状态、使用说明与关于页面。
- 受限 `ContentProvider` 跨进程配置桥接，仅允许模块自身、系统 UID、SystemUI 与 `android` 调用。
- GitHub Actions 自动构建 Debug APK，以及在推送 `v*` 标签时构建、签名并发布正式 Release。

### 适配

- HyperOS 3.0.305（Android 16），系统界面 `16.03.251211.r`。
- LSPosed API 102（libxposed），作用域：`com.android.systemui`、`system`。