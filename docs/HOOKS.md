# Hook 说明

本文记录模块在 HyperOS 3.0.305（Android 16、系统界面 `16.03.251211.r`）上的实际 Hook 点。音量面板不在 SystemUI 主 APK 的 `com.android.systemui.volume` Compose 实现里，而是由该进程动态加载的 `miui.systemui.plugin` 插件提供；真实类为：

- `com.android.systemui.miui.volume.MiuiVolumeDialogView`
- `com.android.systemui.miui.volume.VolumePanelViewController`
- `com.android.systemui.miui.volume.VolumeColumn`
- `com.android.systemui.miui.volume.MiuiRingerModeLayout`
- `com.android.systemui.miui.volume.widget.ExpandCollapseLinearLayout`

所有 Hook 均使用 LSPosed API 102，异常模式为 `PROTECTIVE`。找不到类或方法时只记录警告，不影响宿主。`MiuiVolumeHooks.install` 启动时会尝试通过 `VMRuntime.setHiddenApiExemptions("L")` 解除进程隐藏 API 限制（失败仅记日志），以便反射 HyperOS `AudioManager` 的 `getPlayerVolume` / `setPlayerVolume` 应用级隐藏接口。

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

### 为什么不需要勾选 `miui.systemui.plugin`

- `miui.systemui.plugin` 是 SystemUI 在运行时动态加载的插件 APK（设备路径 `/product/app/MIUISystemUIPlugin/`）。音量面板类虽然来自该包，但本机日志证明它们是在 `com.android.systemui` 进程内加载和实例化的（Hook 日志由 SystemUI 进程输出），不是插件的独立进程。
- 该插件包确实另有自己的进程（LSPosed 作用域列表中的 `miui.systemui.plugin/1000`），但那是给通知、手电筒等其他系统界面插件用的；音量面板不走那条进程。
- LSPosed 的作用域按**宿主进程**注入，因此勾选“系统界面”即覆盖音量面板类；单独勾选 `miui.systemui.plugin` 不会改变音量面板的注入进程，也没有额外效果。
- 分应用音量接口的调用身份同样是 SystemUI：其清单已声明 `MODIFY_AUDIO_ROUTING`、`MODIFY_AUDIO_SETTINGS`、`MODIFY_AUDIO_SETTINGS_PRIVILEGED`、`QUERY_AUDIO_STATE`、`STATUS_BAR_SERVICE` 等权限，增加作用域不会改变调用 uid 或权限。
- 系统框架侧 `AudioService` / `MediaSessionRecord` 的 Hook 仍由 `system` 作用域负责；两侧都不能省略。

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
- Hook `VolumePanelViewController.updateExpandedH(boolean, boolean, boolean)`：原方法执行后读取 `mExpanded`，通知锁钮显隐并追加 / 撤销应用音量列；收起时撤销全部追加、恢复原生布局。
- Hook `VolumePanelViewController.updateColumnH(VolumeColumn)`：原生每次重排列尺寸与可见性后（`setSize` 会把原生列改回 58dp），对 `stream == STREAM_MUSIC` 的列应用媒体锁定，并重新收窄第一页原生列或隐藏第二页原生列。保留 `updateVolumeColumnH(VolumeColumn)` 作为音量变化时的补充同步。
- 应用音量列通过反射创建原生 `VolumeColumn`：用控制器自己的 ClassLoader 加载类，无参构造 + `initColumn(Context, ViewGroup, int stream, boolean important, boolean needShowDialog, boolean expanded)`，参数为 `true, true, false`；inflate 完成后依次 `setExpanded(true)`、`setSliderResource(true)`、`setSliderTintColorList(true)`、`setSize(true, true)`，因此外观、滑块材质、进度条与原生列一致。图标替换为应用图标后清除原生着色（并延迟到原生颜色过渡结束后再次清除），滑块最大值 1000，拖动直接调用 `AudioManager.setPlayerVolume`。
- **必须补绑原生 SeekBar 动画监听器**：原生在 `VolumePanelViewController.initAnimListener(VolumeColumn)` 里给 `MiuiVolumeSeekBar.setSeekBarAnimListener` 赋值；手建的列绕过该路径时 `mSeekBarAnimListener == null`，`onDetachedFromWindow()` 的 `resetView()` 与拖动时的 `updateViewHeight()` 会直接 NPE（v1.1.5 真机崩溃根因）。现在每根应用列 inflate 后立刻反射调用该原生方法；方法缺失或抛错时安装最小 `SeekBarAnimListener` 代理（`getHeightArray()` 返回 `{0,0,0,0}`，`resetView()` 复位缩放位移）。
- 应用列按最终下标一次 `addView` 插入，不做“先加再删”的重排，避免一次 detach 触发 `resetView()`。
- 第一页：原生列 + 媒体列之后的应用列 = 五列（本机四列时）。列根、滑块、进度条背景与进度条统一收窄为 48×172dp，列左右各 3dp 边距（5×48 + 5×6 = 270dp，不超过原生 274dp 内容宽）；没有应用播放时显示原生四列且无圆点。原生 `updateColumnH` 不会改列根 `LayoutParams`，所以收窄前会保存列根原始宽高，还原时写回后再调用一次原生 `updateColumnH` 恢复内边距与滑块尺寸。
- 第二页及之后：只隐藏原本可见的原生列，每页最多 5 个应用列，同样重建为 48dp 原生列；内容宽通过列容器 `LayoutParams` 固定为 `miui_volume_content_width_expanded_4stream`（274dp），翻页后列保持居中。收起前先同步移除追加列、移除页码条并还原原生列，再让原生执行收起重挂载。
- 面板底部在 `volume_dialog_content` 帧布局中叠加一条 12dp 高、贴底的半透明胶囊圆点页码条（每个圆点可点，整条可点翻到下一页），不遮挡原生图标（图标底边距 14dp）。
- 左右轻滑翻页：Hook 插件 `widget.ExpandCollapseLinearLayout.onInterceptTouchEvent(MotionEvent)`，`ACTION_UP` 时若横向位移超过 42dp 且横向分量占优则翻页；不在 MOVE 中途重建页面，避免打断原生纵向滑块拖动。翻页时列容器先平移淡出 90ms，重建后从反方向滑入 140ms，动画期间忽略新手势，收起面板立即复位。
- 播放列表来自 `AudioManager.getActivePlaybackConfigurations()` + `registerAudioPlaybackCallback`（160ms 防抖）；面板每次展开都会重新加载一次。

### 3. 媒体音量锁定胶囊

- 在原生 `MiuiRingerModeLayout` 内的纵向按钮列 `miui_ringer_btn_layout` 顶部插入一枚白色横胶囊 `LockCircle`（58×40dp、圆角 20dp，与原生静音 / 免打扰按钮同形），其后跟 1px×10dp 透明间隔；图标取插件原生 `ic_device_lock_off` / `ic_device_lock_on`，未锁为深色、锁定时转为蓝色（`#FF3482FF`）。
- 锁钮是原生面板内的真实子 View，点击由原生窗口分发生效；点击通过 `StateClient.setLockedAsync` 写入模块配置并弹出提示（锁定百分比 / 已解锁），`LockUi` 监听配置变化刷新所有锁钮。
- 三点展开后 `LockUi.setExpanded(true)` 把锁钮和间隔一并置为 `GONE`（Hook `VolumePanelViewController.updateExpandedH` 与 `MiuiRingerModeLayout.updateExpandedH(boolean)`），收起后按总开关恢复；不手工修改原生背景尺寸，折叠 `wrap_content` 面板随内容自然增高。
- 关闭“启用音量面板增强”时锁钮与间隔 `GONE`，面板回到原生高度。
- 资源 id 全部按资源名通过插件包名查找，不硬编码 id；插件 `getApplicationContext()` 为 `null` 时使用 `Ui.safeApp()` 兜底。

### 4. 禁止原生媒体滑块拖动

- Hook `VolumePanelViewController.showH(int)`：记录当前控制器并刷新锁钮 / 应用列状态；
- `NativeVolumeLock.applyColumn` 在锁定时把原生媒体列的 `slider`（`SeekBar`）设为禁用、透明度 0.45，并挂接消费全部触摸事件的监听器；解锁时恢复原 enabled 状态、透明度与监听器（不再添加透明遮罩子 View，避免 `MATCH_PARENT` 子 View 把折叠面板撑高）；
- `updateColumnH` / `updateVolumeColumnH` 之后都会重新应用锁定状态；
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
- 不再要求 `flags` 含 `FLAG_FROM_KEY` / `FLAG_SHOW_UI`：HyperOS 在部分硬件按键路径上 flags 为 0，旧条件会让锁形同虚设；现在锁定期间所有媒体流调整一律拦截。

命中时仅把方向改成 `ADJUST_SAME`，保留 flags，因此音量面板仍会弹出或刷新，但媒体音量不变；每 1.5 秒最多打印一条 `media lock: blocked adjust ...` 日志便于验收。

### 2. `MediaSessionRecord.adjustVolume(...)`

Android 16 的 8 参数签名是 `(int direction, int flags, String packageName, String attributionTag, int uid, int pid, boolean asSystemService, int keyEventMode)`。实现按类型扫描 `boolean` 参数取 `asSystemService`，`direction` / `flags` 固定为索引 0 / 1；命中 `asSystemService` 且本地播放、目标流为 `STREAM_MUSIC` 时把索引 0 改成 `ADJUST_SAME`。旧实现把索引 4 的 uid 当布尔值，`ClassCastException` 被吞，Hook 实际从未拦截。

### 3. 状态校验

`isLocked` 每次媒体音量调整都先同步调用 `StateClient.fetchNow(context)` 读取 Provider，只有 Provider 不可达时才回退到内存缓存。早期版本先信缓存里的 `enabled`、再用 700ms 限频复核；在模块 App 里关闭再打开增强开关后，一次漏掉的 ContentObserver 通知会让 system_server 的缓存长期停在 `enabled=false`，缓存门槛直接放行，锁钮就此失效。`AudioService.systemReady` 仍会触发进程握手与缓存预热。

### 4. 跨进程通知

`ConfigStore` 每次写入都会 `ContentResolver.notifyChange(STATE_URI)`，SystemUI 与 system_server 的 `StateClient` 都注册了 `ContentObserver`，收到后异步刷新缓存。

## 跨进程配置桥

`ConfigProvider`（authority `com.hyperos.volumecontrol.provider`，`exported=true`）允许模块自身 UID、`UID 0`、`system_server`、`com.android.systemui` 调用。方法：

- `get_state`
- `set_enabled`
- `set_locked`
- `set_app_volume`
- `mark_hooked`

每次写入递增 `rev` 并 `notifyChange`。配置保存在模块 App 私有 SharedPreferences；服务进程只保留内存只读缓存，读取方使用 ContentObserver 刷新。
