# Hook 说明

本文记录模块在 HyperOS 3.0.305（Android 16、系统界面 `16.03.251211.r`）上的实际 Hook 点。音量面板不在 SystemUI 主 APK 的 `com.android.systemui.volume` Compose 实现里，而是由该进程动态加载的 `miui.systemui.plugin` 插件提供；真实类为：

- `com.android.systemui.miui.volume.MiuiVolumeDialogView`
- `com.android.systemui.miui.volume.VolumePanelViewController`
- `com.android.systemui.miui.volume.VolumeColumn`

所有 Hook 均使用 LSPosed API 102，异常模式为 `PROTECTIVE`。找不到类或方法时只记录警告，不影响宿主。

## 作用域与入口

| 项目 | 值 |
| --- | --- |
| SystemUI 作用域 | `com.android.systemui` |
| 系统框架作用域 | `system`（`system_server`） |
| 入口类 | `com.hyperos.volumecontrol.xposed.VolumeControlModule` |
| 元数据 | `META-INF/xposed/module.prop`、`java_init.list`、`scope.list` |
| 系统界面进程 | `onPackageLoaded` → `SystemUiHooks.install` |
| 系统框架进程 | `onSystemServerStarting` → `SystemServerHooks.install` |

`com.android.systemui` 和 `system` 必须同时在 LSPosed 模块作用域中勾选；只启用模块总开关不会调用入口类。

## 连接状态握手

`SystemUiHooks.install` 会尽早获取 Context 并调用 `StateClient.ensureStarted(..., "systemui")`，用受限 Provider 写入 `hooked_systemui` 时间戳。随后还会通过 `SystemUIApplication.attachBaseContext(Context)` / `onCreate()` 再调用一次（幂等）。握手写入失败时每 2 秒重试；同时，来自 SystemUI / `system_server` 的成功 Provider 调用本身也会静默写入对应标记，因此即使启动早期的显式握手写入失败，连接状态也能在首次成功读配置后恢复。

`SystemServerHooks.install` 在回调可用时立即初始化，并在 `AudioService.systemReady()` 之后再次调用 `startBridge`，写入 `hooked_system`。第一个音量键路径也会惰性初始化缓存。模块 App 只有在两项时间戳都非 0 时显示“已连接”。

## SystemUI 侧

### 1. 定位 `miui.systemui.plugin` 类加载器

`MiuiVolumeHooks.install` 同时使用三种发现路径：

1. `ClassLoader.loadClass(String, boolean)` Hook：看到目标音量类名后，把实际 ClassLoader 投递到主线程安装 Hook；
2. 读取 `com.miui.systemui.plugin.PluginInstanceInjector.sClassLoaders` 中的 ClassLoader；
3. 主线程每 250ms 重试，最长约 30 秒，以覆盖插件在 SystemUI 启动后才加载的情况。

找到类后只安装一次 Hook。

### 2. 原生展开面板 → 增量追加应用音量列

- 三点按钮完全不拦截：点击后仍走原生 `VolumePanelViewController.onExpandClicked()`，系统自己显示展开面板、播放原生展开动画、决定窗口尺寸。
- Hook `VolumePanelViewController.updateExpandedH(boolean, boolean, boolean)`：原方法执行后（此时原生列已挂好）再追加我们的列；收起时（第一个参数为 false）撤销全部追加、恢复原生布局。
- Hook `VolumePanelViewController.updateVolumeColumnH(VolumeColumn)`：原生重排某列后同步我们的列样式，防止被原生改回。
- 应用音量列通过反射创建原生 `VolumeColumn`：无参构造 + `initColumn(Context, ViewGroup, int stream, boolean important, boolean needShowDialog, boolean expanded)`，因此外观、滑块材质、进度条与原生列完全一致；图标替换为应用图标，滑块最大值 1000，拖动直接调用 `AudioManager.setPlayerVolume`。
- 第一页：原生四列 + 媒体列之后的应用列 = 五列。五列等比收窄为 48dp 宽、6dp 间距（5×48 + 5×6 = 270dp，仍在原生 274dp 内容宽内）；收窄记录在 `SAVED_LAYOUT` 中，收起或关闭功能时逐项还原。
- 第二页及之后：隐藏原生列，按每页 5 个应用重建应用列；面板底部叠加一条原生风格的页码条（半透明胶囊 + 圆点），左右轻扫或点按翻页。页码条是追加的独立 View，不改变原生列容器层级。
- 播放列表来自 `AudioManager.getActivePlaybackConfigurations()` + `registerAudioPlaybackCallback`（160ms 防抖）；前台任务不在播放时，把第一个活跃播放应用放在媒体之后，保证第一页仍为五列。

### 3. 锁定圆钮

- 在原生 `MiuiRingerModeLayout` 内部、静音 / 免打扰行之前追加一行：一行只放一枚 48dp 白色圆形按钮 `LockCircle`，尺寸与静音、免打扰圆钮一致并同样居中；图标取插件原生 `ic_device_lock_off` / `ic_device_lock_on`，锁定时图标转为蓝色。
- 因为它是原生面板内的真实子 View，点击区域、窗口触摸分发与系统按钮一致，不再出现“点了没反应”。
- 点击通过 `StateClient.setLockedAsync` 写入模块配置；`LockUi` 监听配置变化刷新文案与图标。
- 追加后调用原生 `MiuiVolumeDialogView.updateVolumePanelSize()` 让系统按新内容高度重新计算面板与玻璃背景；**不再** Hook `updateExpandBgSize`、不再手工加高 `mExpandBgView`（v1.1.2 右侧音量条背景被拉长即由此产生）。
- 关闭“启用音量面板增强”时胶囊 GONE，面板回到原生高度。

### 4. 禁止原生媒体滑块拖动

- Hook `VolumePanelViewController.showH(int)`：记录当前控制器；
- Hook `VolumePanelViewController.updateVolumeColumnH(VolumeColumn)`：对 `stream == STREAM_MUSIC` 的列调用 `NativeVolumeLock.applyColumn`；
- 锁定时为媒体列添加透明触摸遮罩，同时禁用对应的 `SeekBar`；解锁时移除遮罩并恢复；
- 原生控制器、音量列和滑块都通过反射读取 public 字段，不修改插件资源。

### 5. 阻止 UI 写入媒体音量

- Hook `AudioManager.setStreamVolume(int, int, int)`（仅当调用栈来自 `com.android.systemui.volume.*`、`com.android.systemui.miui.volume.*` 或 `com.android.settingslib.volume.*`）；
- 仅当配置为“已启用且已锁定”且流为 `STREAM_MUSIC` 时拦截；
- 拦截前会再次同步 Provider。若 Provider 不可达或无锁，则放行，避免陈旧缓存导致音量无法调节。

## system_server 侧

### 1. `AudioService.adjustStreamVolume(...)`

同时查找类层次中所有名字为 `adjustStreamVolume`、前三个参数为 `int` 的重载（Android 16 包含公开入口和核心实现）。条件：

- 功能已启用且媒体锁定；
- `streamType == STREAM_MUSIC`；
- `direction != ADJUST_SAME`；
- `flags` 含 `FLAG_FROM_KEY` 或 `FLAG_SHOW_UI`。

命中时仅把方向改成 `ADJUST_SAME`，保留 flags，因此音量面板仍会弹出或刷新，但媒体音量不变。

### 2. `MediaSessionRecord.adjustVolume(...)`

8 参数方法 `(String packageName, String opPackageName, int pid, int uid, boolean asSystemService, int direction, int flags, boolean useSuggested)`。命中 `asSystemService`、带 `FLAG_SHOW_UI`、本地播放且目标流为 `STREAM_MUSIC` 时同样改为 `ADJUST_SAME`，覆盖媒体会话分发路径。

### 3. 状态校验

`isLocked` 先读内存缓存；缓存显示锁定后，再同步读取一次 Provider。Provider 读取失败时按未锁定处理（fail-open），避免用户取消锁定后因旧缓存而继续无法调节音量。`AudioService.systemReady` 会触发进程握手与缓存预热。

## 跨进程配置桥

`ConfigProvider`（authority `com.hyperos.volumecontrol.provider`，`exported=true`）允许模块自身 UID、`UID 0`、`system_server`、`com.android.systemui` 调用。方法：

- `get_state`
- `set_enabled`
- `set_locked`
- `set_app_volume`
- `mark_hooked`

每次写入递增 `rev` 并 `notifyChange`。配置保存在模块 App 私有 SharedPreferences；服务进程只保留内存只读缓存，读取方使用 ContentObserver 刷新。
