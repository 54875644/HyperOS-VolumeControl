# 更新日志

本项目的版本遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

## v1.1.9 — 2026-12-27

### 修复

- 修复应用音量列与铃声列一直重叠到按音量键才分开：固定宽度的列容器在面板过渡期间可能丢掉 `requestLayout()`，应用列插入后没有重新排版，两根列停在同一个 x。现在插入后显式请求 `container` 与父容器的布局，并在下一帧再请求一次；48ms 后如果检测到两列 `getLeft()` 仍然相同，直接调用原生 `updateColumnH()` 做一次与音量键等价的重新排版，再让模块重新收窄。
- 修复从滑块上开始横滑无法翻到第二页、只能点底部圆点：滑块会先拿到 `MiuiVolumeSeekBar.dispatchTouchEvent`，面板容器的 `onInterceptTouchEvent` 可能收不到后续 MOVE/UP。现在同时从 `MiuiVolumeSeekBar.dispatchTouchEvent` 喂给翻页手势识别；判定改用屏幕坐标，两条触摸路径不会互相覆盖起点。

### 变更

- 版本号更新为 1.1.9（versionCode 10）。

## v1.1.8 — 2026-12-27

### 修复

- 修复刚点开三点展开面板时，应用音量列与铃声列重叠、按下音量键后铃声列才跳到第三列：原生展开动画持续 300ms，应用列原先在 `updateExpandedH` 返回 40ms 后插入，正好落在动画过程中；新列直接停在最终位置，而铃声列还在从折叠位置移动，于是两根滑块叠在一起。现在展开后的第一次重建会等到原生动画结束（340ms）再插入应用列；动画期间只收窄 / 恢复原生列，不再改动列容器。

### 变更

- 版本号更新为 1.1.8（versionCode 9）。

## v1.1.7 — 2026-12-27

### 修复

- 修复在模块 App 里关闭再打开“启用音量面板增强”后，锁钮偶尔失效、硬件音量键仍能调节媒体音量：`SystemServerHooks.isLocked` 原先先读内存缓存的 `enabled`，缓存为 `false` 就直接放行，后面的 700ms 限频复核永远没有机会执行；一次漏掉的 ContentObserver 通知就会让 system_server 一直以为模块已关闭。现在每次媒体音量调整都先同步读取 Provider，只有 Provider 不可达时才退回缓存。
- 修复锁钮点击本身可能被陈旧状态短路：`LockUi.toggleLock` 改为先 `fetchNow` 读取 Provider，再决定锁定 / 解锁，不再依赖 SystemUI 内存里的旧 `enabled`。
- 修复面板重新打开时锁钮图标可能显示上一次开关留下的旧状态：面板 `showH` 后主动刷新一次状态。
- 修复有应用播放时首次展开三点面板偶发缺少铃声列（只剩媒体 / 应用 / 闹钟 / 通知四列），按一下音量键后铃声列才出现并排到第三列：第一页样式化后显式保证 `STREAM_RING` 列可见，并在收起前先恢复被第二页隐藏的原生列，避免 `GONE` 状态跨收起残留。

### 变更

- 版本号更新为 1.1.7（versionCode 8）。

## v1.1.6 — 2026-12-27

### 修复

- 修复展开面板拖动任意滑块导致 SystemUI 崩溃重启并进入 LSPosed 安全模式：追加的 `VolumeColumn` 绕过了原生 `VolumePanelViewController.initAnimListener(VolumeColumn)`，其 `MiuiVolumeSeekBar` 的 `mSeekBarAnimListener` 为 `null`，`resetView()` / `updateViewHeight()` 直接 NPE。现在每根应用列在 inflate 后立即绑定原生监听器；原生方法缺失或抛错时安装最小代理监听器兜底。
- 修复上述 NPE 的另一触发点：应用列改为一次插入到最终下标，不再“先 addView 再 removeView 重排”，避免无意义的 detach → `resetView()`。
- 修复锁定后硬件音量键仍能调整媒体音量：system_server 侧不再依赖 `FLAG_FROM_KEY` / `FLAG_SHOW_UI`，锁定期间所有 `STREAM_MUSIC` 的 `adjustStreamVolume` 都改为 `ADJUST_SAME`；`MediaSessionRecord.adjustVolume` 按 Android 16 的 8 参数签名正确取 `direction` / `enabled` / `asSystemService`（原实现把索引 4 的 uid 当布尔值，异常被吞掉，Hook 实际从未拦截）。
- 修复 `StateClient` 首次读不到锁定状态：system_server 在判定前最多每 700ms 向 Provider 复核一次（`verifyLocked`），即使 ContentObserver 通知丢失或 Provider 冷启动，第一次按键也能正确拦截。
- 修复隐藏 API 豁免没有生效：`Class.getDeclaredMethod` 的反射调用把 `Class[]` 包在 `Object[]` 里，参数类型不匹配；改为 `(Object) new Class[]{String[].class}`。

### 变更

- 翻页加入滑动动画：横向手势松开后先让列容器向左/右滑出并淡出，重建目标页后再从反方向滑入；翻页期间忽略新手势，收起面板时立即复位动画。
- 翻页判定改为 `ACTION_UP` 提交（阈值 42dp），不再在拖动中途重建页面，避免原生滑块手势被打断。
- 版本号更新为 1.1.6（versionCode 7）。

## v1.1.5 — 2026-12-27

### 修复

- 修复锁定后折叠小面板被撑成屏幕高的长条：删除向 `VolumeColumn` 根视图添加 `MATCH_PARENT` 透明盾牌的做法，改为禁用原生媒体 `SeekBar`、置灰并挂接消费触摸的监听器。
- 修复锁钮样式与原生不一致：重做为与静音 / 免打扰按钮相同的 58×40dp、圆角 20dp 白色横胶囊，图标 28dp，使用插件原生锁图标；不再使用 48dp 圆形按钮。
- 修复锁钮位置错误与重叠：不再把整行插到 `MiuiRingerModeLayout` 根，而是把胶囊和 10dp 间隔插入原生纵向 `miui_ringer_btn_layout` 首位（静音按钮之前），折叠面板随内容自然增高。
- 修复点击锁钮无反应：插件 `PluginContextWrapper.getApplicationContext()` 返回 `null`，统一改用 `Ui.safeApp()` 获取 `AudioManager` 与 `Context`，点击可正确写入锁定状态并弹出提示。
- 修复展开面板仍显示锁钮：Hook `VolumePanelViewController.updateExpandedH` 与 `MiuiRingerModeLayout.updateExpandedH(boolean)`，展开时锁钮和间隔一并隐藏，收起后按总开关恢复。
- 修复第一页没有应用音量列：
  - 用插件控制器自己的 ClassLoader 加载 `VolumeColumn`（不再用 boot ClassLoader，后者为 `null`）；
  - `initColumn(...)` 按 `important=true`、`needShowDialog=true`、`expanded=false` 传入，完成 inflate 后再 `setExpanded(true)`、`setSliderResource(true)`、`setSize(true, true)`；
  - 应用图标设置后清除原生着色并在颜色过渡结束后再次清除，避免应用图标变成单色剪影；
  - 新增 Hook `VolumePanelViewController.updateColumnH(VolumeColumn)`，原生每次重排列尺寸后重新应用 48dp 收窄或第二页隐藏。
- 修复五个收窄列内部滑块仍为 58dp 导致互相叠压：列根与内部 `slider` / `progressViewBg` / `progressView` 统一为 48×172dp，行内边距 3dp（5×(48+6)=270dp ≤ 原生 274dp 内容宽）。
- 修复原生列宽度无法还原：`updateColumnH` 只重设内边距与滑块尺寸、不改列根 `LayoutParams`，现在额外保存每个原生列根的原始宽高并在还原时写回；第二页只隐藏原本可见的原生列，回到第一页 / 收起时只恢复这些列，不再强制把原生 GONE 的流显示出来。
- 收起前先同步移除追加列并还原原生列，避免原生收起重挂载子 View 时把应用列短暂闪现在小面板中。

### 变更

- 新增左右滑动翻页：在插件 `ExpandCollapseLinearLayout.onInterceptTouchEvent` 上判定横向手势（位移 >48dp 且横向分量为主），不干扰纵向滑块拖动；底部圆点与页码条点按仍可切换，页码条缩至 12dp 高并贴底，不再遮挡图标。
- 分页时把列容器固定为原生 274dp 内容宽，第二页应用列同样居中显示。
- 分应用音量继续调用系统 `AudioManager` 原生应用级接口 `getPlayerVolume(String)` / `setPlayerVolume(AudioPlaybackConfiguration, float)`；启动时尝试隐藏 API 豁免并记录接口解析日志，缺少接口时回退到保存值。
- 清理硬编码插件资源 ID，全部改为按资源名查找。
- 版本号更新为 1.1.5（versionCode 6）。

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