# Hook 说明

本文记录模块在 HyperOS 3.0.305（Android 16）上的 Hook 点与实现约定。所有反射定位都按方法名 + 参数数量宽松匹配，并在失败时输出 `VolumeControl/SystemUI` 或 `VolumeControl/System` 警告，不影响宿主其他功能。

## 作用域

| 作用域 | 进程 | 入口 |
| --- | --- | --- |
| `com.android.systemui` | SystemUI | `VolumeControlModule.onPackageLoaded` → `SystemUiHooks.install` |
| `system` | `system_server` | `VolumeControlModule.onSystemServerStarting` → `SystemServerHooks.install` |

`META-INF/xposed/module.prop`：`minApiVersion=102`、`targetApiVersion=102`、`staticScope=true`、`exceptionMode=protective`。

## SystemUI 侧

### 1. `com.android.systemui.SystemUIApplication.onCreate()`

- 时机：SystemUI 进程创建完成。
- 作用：初始化 `StateClient`（注册 `ContentObserver` + 首次异步拉取配置）、初始化 `LockUi` 监听；通过受限 Provider 标记 `hooked_systemui`。

### 2. 主音量面板注入锁定按钮

- 新实现：`com.android.systemui.volume.dialog.VolumeDialog.onCreate(Bundle)`，在 `setContentView(layout/volume_dialog.xml)` 之后调用 `LockUi.onDialogShown(dialog)`。
- 备用旧实现：`com.android.systemui.volume.VolumeDialogImpl.initDialog(int)`，读取 `mDialog` 字段并调用 `LockUi.onDialogShown(dialog)`。
- 定位按钮：先按资源名 `volume_dialog_settings`（`id`）查找，找不到再回退 `settings`（旧布局）。
- 注入结构：把原三点按钮包进竖向 `LinearLayout` 列，在三点按钮正下方追加 40dp 的 `LockToggleView`（锁形图标），仍放回原父容器。
- 状态刷新：
  - 功能关闭：锁定按钮 `GONE`，滑块恢复；
  - 未锁定：锁定按钮显示开锁图标，滑块可拖动；
  - 锁定：按钮变为强调色实心圆 + 闭锁图标；主滑块容器 `volume_dialog_main_slider_container`（或回退 `volume_dialog_slider`）透明度降为 0.42，并在滑块区域覆盖一层透明触摸遮罩（`LockUi` 为根容器动态添加并跟随滑块位置）以拦截 Compose 子视图的触摸拖动。
- 点击锁定按钮：读取 `AudioManager.getStreamVolume(STREAM_MUSIC)` 与 `getStreamMaxVolume(STREAM_MUSIC)` 记录当前档位与最大档位，通过 `StateClient.setLockedAsync` 写入配置并同步提示 Toast；再次点击解锁。

### 3. `android.app.Dialog.show()`

- 调用栈匹配：`com.android.systemui.volume.ui.navigation.VolumeNavigator`（或旧类 `com.android.systemui.volume.VolumePanelDialog`）→ 判定为三点菜单底部面板对话框。
- 功能开启时：
  - 先将对话框窗口设为透明、全屏、去背景遮罩，并暂时把窗口 alpha 降为 0；
  - 轮询等待系统 Compose 首帧组合为对话框写入 `OnDismissListener`（该监听负责把 `VolumePanelGlobalStateInteractor.setVisible(false)`，确保关闭后下一次点击三点还能重新打开面板）；
  - 拿到监听后取下 `android.R.id.content` 的原内容，替换为 `VolumePanelSheetView`（纯 Framework View 自定义面板），恢复窗口 alpha 并全屏显示；
  - 若等待超时仍未拿到监听，则恢复原面板显示，避免破坏系统面板重复打开流程。
- 功能关闭时：不替换，保持系统原生三点面板。

### 4. `android.media.AudioManager.setStreamVolume(int,int,int)`

- 仅在 SystemUI 进程、功能开启且锁定媒体流时，对来自 `com.android.systemui.volume.*` / `com.android.settingslib.volume.*` 调用栈的媒体流（`STREAM_MUSIC`）设置请求直接返回。
- 作为主面板与自定义面板滑块禁用之外的双重保护；其他应用通过自身进程调用 `setStreamVolume` 不受影响。

## `system_server` 侧

### 1. `com.android.server.audio.AudioService.adjustStreamVolume(...)`

- 同时查找并 Hook 类层次中所有名为 `adjustStreamVolume` 且前 3 个参数为 `int` 的重载（Android 16 AOSP 包含 4 参公开入口与 10 参核心实现）。
- 条件：功能开启且已锁定、`streamType == STREAM_MUSIC`、`direction != ADJUST_SAME`，且 `flags` 含 `FLAG_FROM_KEY(0x1000)` 或 `FLAG_SHOW_UI(0x1)`。
- 处理：复制参数，仅把 `direction` 改为 `AudioManager.ADJUST_SAME(0)`；保留 `flags` 及其他参数。
- 效果：`AudioService` 最终仍会调用 `sendVolumeUpdate()` → `mVolumeController.postVolumeChanged(streamType, flags)`，SystemUI 音量面板照常弹出 / 刷新，但音量档位不变；连续按音量键也不会改变媒体音量。

### 2. `com.android.server.media.MediaSessionRecord.adjustVolume(...)`

- 8 参数方法：`(String packageName, String opPackageName, int pid, int uid, boolean asSystemService, int direction, int flags, boolean useSuggested)`。
- 条件：`asSystemService == true`、`direction != ADJUST_SAME`、`flags` 含 `FLAG_SHOW_UI`、会话音量类型为本地播放（`mVolumeType == 0`）、目标流解析为 `STREAM_MUSIC`，且配置为已锁定。
- 处理：复制参数并将 `direction` 改为 `ADJUST_SAME`，覆盖经 `MediaSessionService` / `MediaSessionRecord` 分发的硬件音量键路径。

### 3. 配置同步

- 进程启动时尝试通过 `ActivityThread.currentActivityThread().getSystemContext()` 取得系统 Context，调用 `StateClient.ensureStarted(..., "system")` 标记 `hooked_system`。
- 音量键高频路径使用内存缓存 `StateClient.getSync(context)`；仅在尚未加载时做一次同步 `ContentResolver.call`，之后依靠 `ContentObserver` 异步刷新，避免在 AudioService 调整路径上频繁跨进程等待。

## 跨进程配置桥

- `ConfigProvider`（authority `com.hyperos.volumecontrol.provider`，`exported=true`）：
  - 允许调用方：模块自身 UID、`UID 0 / 1000`、包名为 `com.android.systemui` 或 `android` 的 UID；
  - 方法：`get_state`、`set_enabled`、`set_locked`、`set_app_volume`、`mark_hooked`。
- 配置存储在模块 App 私有 `SharedPreferences`（`volume_control_config`）；任意修改均递增 `rev` 并 `ContentResolver.notifyChange`。
- `StateClient` 维护本地 `VolumeState` 快照、主线程监听回调、乐观更新与单线程写队列；`VolumePanelSheetView` 监听锁 / 开关变化并刷新页面，`LockUi` 监听并同步所有已显示音量对话框。

## 自定义三点面板

- `VolumePanelSheetView`：底部 28dp 圆角 sheet + 拖拽条 + 标题栏 + 关闭按钮；内容卡片每页最多 5 行；底部翻页栏（仅多页时显示）。
- 第一页：`STREAM_MUSIC` 媒体 → 前台活跃播放应用（如有）→ `STREAM_VOICE_CALL` 通话 → `STREAM_RING` 铃声 → `STREAM_ALARM` 闹钟。
- 后续页：其余活跃播放应用，每页 5 个。
- 数据源 `AudioApps`：
  - `AudioManager.getActivePlaybackConfigurations()`；
  - 过滤 UID < 10000、`com.miui.miwallpaper`、`com.android.systemui`、非 `PLAYBACK_STATE_STARTED(2)`、音频用途非 `USAGE_MEDIA` 且控制流非 `STREAM_MUSIC` 的配置；
  - 通过 `ActivityManager.getRunningTasks(1)` 顶栈包名标记前台应用，若顶栈应用不在活跃播放列表则取排序后的首个活跃播放应用为前台；
  - 音量读取顺序：模块保存值 → 反射 `AudioManager.getPlayerVolume(String)` → 1.0；
  - 写入：反射 `AudioManager.setPlayerVolume(AudioPlaybackConfiguration, float)`，并在滑块结束拖动后持久化到模块配置。
- 生命周期：`onDetachedFromWindow` 注销播放回调、`VOLUME_CHANGED_ACTION` 广播接收器与 `StateClient` 监听。
- 视觉：`Ui` 提供深浅强调色板与圆角 / 水波纹绘制；`GlyphView` 使用 Canvas 自绘媒体、电话、铃声、闹钟、锁、关闭、翻页箭头图标；`MiuixSeekBar` 为圆角轨道 + 圆形拇指的 Framework 自绘滑块。整体采用 HyperOS / Miuix 卡片式设计语言，不依赖 AndroidX 运行时。