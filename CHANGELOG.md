# 更新日志

本项目的版本遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

## v1.1.4 — 2026-12-27

### 修复

- 修复第一页没有应用音量列：改为先用展开容器里的真实子 View 定位媒体列，再在其后插入应用列（v1.1.3 因误判父层而整列跳过，才会出现“四列 + 第二页圆点”）。
- 应用列创建增加回退：原生 `VolumeColumn.initColumn` 失败时，直接 inflate 插件原生列布局 `miui_volume_dialog_column` 并手动接线滑块。
- 修复锁按钮样式不一致：改为 48dp 白色圆形按钮，与静音 / 免打扰圆钮同尺寸、同位置，单独一行居中。

### 变更

- 第一页固定为 媒体 → 应用 → 通话 → 铃声 → 闹钟；无播放应用时保持原生四列。
- 增加关键路径日志，便于定位插件反射差异。
- 版本号更新为 1.1.4（versionCode 5）。

## v1.1.3 — 2026-12-27

### 修复

- 修复锁定后右侧音量条背景被拉长：删除 `MiuiVolumeDialogMotion.updateExpandBgSize` Hook，不再手工加高 `mExpandBgView`，改由原生 `updateVolumePanelSize()` 按内容高度重算。
- 修复锁定按钮点击无效：按钮改为 `MiuiRingerModeLayout` 内部的原生胶囊，触摸分发与系统按钮一致。
- 修复锁定按钮样式不统一：改为与静音 / 免打扰同款的白色胶囊，图标使用插件原生 `ic_device_lock_off` / `ic_device_lock_on`。
- 修复第一页没有应用音量列：恢复“顶部任务不在播放时取第一个活跃播放应用”的兜底。

### 变更

- 彻底移除替换式面板（`VolumePanelHost`、`VolumeBarPanelView`、`MiuixVerticalSlider`、`GlyphView`、`LockToggleView`），三点按钮重新交回系统原生展开面板。
- 展开面板改为增量注入：媒体音量列之后追加一列应用音量，第一页由四列变五列，各列等比收窄到 48dp、间距 6dp。
- 其余播放应用排到第二页及之后，底部新增原生风格页码条，支持轻扫与点按翻页。
- 版本号更新为 1.1.3（versionCode 4）。

## v1.1.2 — 2026-12-27

### 修复

- 修复点击三点后自定义面板窗口被测量成 115×1217、只剩一条黑色细条的问题；在 `setContentView()` 之后再设置全屏窗口属性。
- 修复 SystemUI / system_server 的连接状态回写竞态：Provider 首次调用失败时自动重试，并在 SystemUI / system_server 成功读取配置时自动记录连接标记。
- 修复“未勾选锁定却仍然锁定”：锁定判断改为同步校验最新配置，取消锁定后不再被缓存锁住。

### 变更

- 三点菜单改为系统原版竖向音量条风格 + Miuix 配色；第一页五列为媒体、前台播放应用、通话、铃声、闹钟，其他应用从第二页开始，支持横向滑动和页码点翻页。
- 锁定按钮从三点按钮下方移到媒体音量条与静音按钮之间，改为 Miuix 圆形图标按钮；插入锁定行时同步扩展原生面板背景高度，避免内容被背景裁剪。
- 只有真正处于前台且正在播放的应用才会排到媒体音量之后，其余播放应用保持在第二页以后。
- 移除旧的底部卡片式音量面板。
- 版本号更新为 1.1.2（versionCode 3）。

## v1.1.0 — 2026-12-27

### 修复

- 修正 SystemUI Hook 目标：改为 HyperOS 实际使用的 `miui.systemui.plugin` 音量插件（`MiuiVolumeDialogView` / `VolumePanelViewController`），不再错误等待 SystemUI 主 APK 的 Compose `VolumeDialog`。
- 修复“锁定按钮没有显示”：在真实音量面板的三点按钮正下方注入锁定按钮，并确保三点按钮可点击。
- 修复“分应用音量列表没有显示”：在三点按钮点击时显示新的分应用音量面板，第一页按“媒体 → 前台播放应用 → 通话 → 铃声 → 闹钟”排列，其他播放应用排后续页面。
- 修复“未勾选锁定却仍然锁定”：锁定时先同步读取模块最新配置，取消锁定后不会因旧缓存继续拦截媒体音量；Provider 不可达时按未锁定处理。
- 增强 LSPosed 连接握手：SystemUI 在包加载后即通过 `ActivityThread` Context 初始化；系统框架在 `AudioService.systemReady()` 后再握手，减少“已启用模块但一直未连接”的情况。
- 模块 App 明确说明：启用模块总开关后，还必须进入模块作用域勾选“系统界面”和“系统框架”。

### 变更

- 原生媒体音量列在锁定时增加触摸遮罩并禁用滑块，解锁后恢复；媒体锁定仍通过 `AudioService` 与 `AudioManager` 双层拦截。
- 分应用音量优先读取系统 `getPlayerVolume`，模块保存值仅作为系统接口不可用时的回退显示。
- 版本号更新为 1.1.0（versionCode 2）。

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