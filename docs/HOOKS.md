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

### 2. 三点按钮 → 新版分应用面板

- Hook `MiuiVolumeDialogView.showH(Runnable)` 与 `notifyAccessibilityChanged(boolean)`：执行原方法后，在 `volume_expand_button` 上安装点击监听，并在 `MiuiVolumeDialogView` 的 `volume_dialog_container` 与 `miui_volume_ringer_layout` 之间插入独立锁定行。
- 点击三点时，监听器调用 `MiuiVolumeDialogView.mCallback.onExpandClicked()`，最终进入 `VolumePanelViewController.onExpandClicked()`。
- Hook `VolumePanelViewController.onExpandClicked()`：
  1. 同步读取最新配置；
  2. 如果不是控制中心或全屏音量面板，则跳过，保留原生行为；
  3. 读取原音量 Dialog 的窗口类型，显示 `VolumePanelHost`（透明全屏 `Dialog`）；
  4. 调用原生 `dismissH(1)` 关闭旧的小音量面板，返回空，不再执行原生展开。
- 新版面板由 `VolumeBarPanelView` 实现：原生 View 复刻系统竖向音量条与 Miuix 配色；第一页为媒体、前台播放应用、通话、铃声、闹钟五列，其他播放应用排第二页以后；支持横向滑动与页码点翻页。
- 窗口属性在 `setContentView()` 之后设置，避免 Android 在安装 DecorView 时把 `MATCH_PARENT` 重置为 WRAP_CONTENT（上一版 115×1217 的细条问题）。窗口类型沿用原生音量 Dialog 的 `2020`，并设置透明背景、全屏、`Gravity.TOP` 与 trusted overlay。

### 3. 锁定按钮

- 锁定行位于 `volume_dialog_container` 之后、`miui_volume_ringer_layout` 之前，即小面板的“媒体音量条下方、静音按钮上方”；按钮本身为 40dp Miuix 圆形图标按钮，不会覆盖音量条。
- 点击后通过 `StateClient.setLockedAsync` 写入模块配置；
- 关闭功能时按钮 GONE，其父行高度收缩为 0；
- 注入后调用原生 `MiuiVolumeDialogView.updateVolumePanelSize()`；Hook `MiuiVolumeDialogMotion.updateExpandBgSize()`，在原生尺寸计算之后按锁定行的高度扩展 `mExpandBgView`，避免锁定行落到玻璃背景之外；
- `LockUi` 监听配置变化，更新所有已注入按钮的图标 / 可见性；
- 关闭“启用音量面板增强”时按钮隐藏，并清除锁定。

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
