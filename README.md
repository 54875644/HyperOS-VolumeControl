# HyperOS VolumeControl

[![Android CI](https://github.com/54875644/HyperOS-VolumeControl/actions/workflows/ci.yml/badge.svg)](https://github.com/54875644/HyperOS-VolumeControl/actions/workflows/ci.yml)
[![Latest Release](https://img.shields.io/github/v/release/54875644/HyperOS-VolumeControl?display_name=tag)](https://github.com/54875644/HyperOS-VolumeControl/releases/latest)
[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)

基于 **LSPosed API 102（libxposed）** 的 HyperOS 模块：在不修改系统分区的前提下，为系统音量面板加入 **分应用音量控制** 与 **媒体音量锁定**。分应用音量直接复用系统 `AudioManager` 的原生应用级音量接口，不引入独立音频引擎。

> 适配目标：**HyperOS 3.0.305**（Android 16），系统界面 `16.03.251211.r`。其他版本可能因类名、方法签名或资源 ID 变化而失效，详见[兼容性](#兼容性)。

## 功能

- **原生面板增量扩展**：点三点仍是系统原生的展开音量面板，模块不替换、不重绘、不改变原生动效与窗口，只在媒体音量列之后**多加一列**。
- **默认五列第一页**：第一页为 媒体音量 → 前台正在播放的应用 → 其余系统原生列（按系统场景，如铃声 → 闹钟 → 通知，通话场景含通话列）。五列等比收窄到 48dp 列宽、行内 3dp 间距（共 270dp，不超过原生 274dp 内容宽）；没有正在播放的应用时保持原生四列、不显示页码圆点。
- **分应用媒体音量**：其余正在播放音频的应用排到第二页及之后；面板底部显示小圆点页码，在列区左右轻滑或点按圆点即可翻页（列区带滑出/滑入动画），翻页后仍保持原生 274dp 内容宽居中显示。
- **调用系统原生分应用音量**：应用列表来自 `AudioManager.getActivePlaybackConfigurations()`，调节直接调用 HyperOS `AudioManager` 的原生应用级隐藏接口 `getPlayerVolume(String)` / `setPlayerVolume(AudioPlaybackConfiguration, float)`，不新建音频引擎或软件混音。
- **媒体音量锁定**：在原生折叠小音量面板的静音 / 免打扰纵向按钮列最上方，新增一枚与系统按钮同款的白色横胶囊锁钮（58×40dp、圆角 20dp、图标 28dp）；三点展开后锁钮自动隐藏。点击后锁定当前媒体音量（0% 也可锁定），再点一次解锁。
  - 锁定后，物理音量键仍可呼出音量面板，但不能改变媒体音量；
  - 主面板媒体滑块会被置灰并屏蔽触摸，三点面板中的媒体滑块也不可调节；
  - 解锁后立即恢复调节。
- **模块 App 控制**：内置“启用音量面板增强”总开关与“锁定当前媒体音量”开关，并显示系统界面 / 系统框架的连接状态与使用说明。
- **关于页面**：展示模块版本、GitHub 仓库、Release、问题反馈与 GPL-3.0 许可证信息。

## 兼容性

| 项目 | 版本 / 说明 |
| --- | --- |
| 系统 | HyperOS 3.0.305（Android 16） |
| 模块框架 | LSPosed，API 102（`minApiVersion=102`、`targetApiVersion=102`） |
| 作用域 | `com.android.systemui`（系统界面）、`system`（系统框架） |
| 系统界面 | `16.03.251211.r`（`com.android.systemui`） |
| 模块包名 | `com.hyperos.volumecontrol` |
| 模块 App minSdk / targetSdk | 29 / 34（compileSdk 36） |
| 模块版本 | 1.1.6（versionCode 7） |

- 仅对 **系统媒体流（`STREAM_MUSIC`）** 的锁定生效；通话音量、铃声音量、闹钟音量以及应用级音量不受锁定影响。
- 分应用列表只包含当前处于播放状态且使用媒体用途 / 媒体控制流的应用，不枚举未播放的已安装应用；若某应用没有向系统注册 `AudioPlaybackConfiguration`，它不会出现在分页面板中。
- 所有 Hook 都通过反射定位并包裹在保护模式（`ExceptionMode.PROTECTIVE`）中；宿主版本变化时会在 LSPosed 日志中输出 `VolumeControl/...` 警告，而不是主动导致宿主崩溃。

## 安装

1. 在 [Releases](https://github.com/54875644/HyperOS-VolumeControl/releases/latest) 下载最新正式版 APK（或从 GitHub Actions 产物下载，建议校验 `SHA256SUMS.txt`）。
2. 在支持 LSPosed API 102 的环境中安装模块 APK。
3. 打开 LSPosed 管理器 → 模块 → 启用 **分应用音量控制（HyperOS VolumeControl）**。
4. **点进这个模块**，在作用域中勾选：
   - **系统界面**（`com.android.systemui`）
   - **系统框架**（`system`，即 `system_server`）

   只打开模块总开关、没有勾选这两项时，系统界面和系统框架都不会注入。

   > **不需要额外勾选 `miui.systemui.plugin`（系统界面组件）**：音量面板类虽然来自该插件 APK，但实际加载并运行在 `com.android.systemui` 进程里；LSPosed 按进程注入，勾选“系统界面”已覆盖。该插件包另有自己的插件进程（LSPosed 作用域列表里能看到 `miui.systemui.plugin/1000`）用于其他系统界面模块，与音量面板无关，给它加作用域也不会改变音量面板的注入进程。
5. 重启系统界面 / 重启手机后打开模块 App；首页“系统界面 / 系统框架”均显示已连接即表示 Hook 生效。
6. 若模块处于关闭或未生效状态，可在模块 App 的“启用音量面板增强”中开启（默认开启）。

> 模块只读写自身应用私有目录与受限 `ContentProvider`，不修改系统分区，不需要 Root 文件写入权限。

## 使用说明

### 分应用音量列

1. 按物理音量键，呼出系统小音量面板。
2. 点击面板上的 **三个点**，进入系统原生的展开音量面板。
3. 第一页显示：**媒体音量 → 前台正在播放的应用 → 其余系统原生列**（例如本机四列为 媒体 → 铃声 → 闹钟 → 通知，此时共五列，每列收窄到 48dp）。
4. 其他正在播放的应用自动排到第二页及之后；面板底部出现小圆点页码，在列区左右轻滑或点按圆点即可翻页。
5. 拖动滑块即可调节对应系统音量或应用级媒体音量；调节走系统原生 `AudioManager` 应用级音量接口 `getPlayerVolume` / `setPlayerVolume`，模块只在系统接口读不到值时回退到最近一次记录。
6. 关闭“启用音量面板增强”后，展开面板立即回到系统原生四列。

### 锁定当前媒体音量

- 在系统小音量面板中，点击静音按钮上方的 **白色横胶囊锁钮**（与静音 / 免打扰按钮同形）即可锁定当前媒体音量；再次点击解锁。
- 锁定后锁钮图标变为蓝色闭锁，同时提示“媒体音量已锁定（X%）”；锁定 0% 时同样生效。三点展开后的原生面板中不显示锁钮。
- 也可以打开模块 App，在“功能设置”中切换“锁定当前媒体音量”开关（使用前需先开启“启用音量面板增强”）。
- 锁定期间：
  - 主音量面板媒体滑块透明度降低且无法触摸拖动；
  - 面板中的“媒体”滑块禁用并变灰；
  - 物理音量键仍可呼出面板，但媒体音量不会改变；应用级音量与其他系统流仍可调节。
- 关闭“启用音量面板增强”会同时清除锁定状态。

### 模块 App 状态说明

- **系统界面**：模块在 `com.android.systemui` 进程加载后完成握手，状态变为“已连接”。
- **系统框架**：模块在 `system_server` 完成启动初始化、`AudioService.systemReady()` 后握手，状态变为“已连接”；若刚安装模块后尚未重启，此处可能保持“未连接”，重启设备即可。
- 两项均连接后，首页顶部状态显示“已连接”。

## 工作原理

模块只做两件事：在 SystemUI 进程里**向原生面板追加**界面元素，在 `system_server` 里拦截媒体音量调节。

| 进程 | 入口 | 作用 |
| --- | --- | --- |
| `com.android.systemui` | `MiuiVolumeDialogView.showH` / `notifyAccessibilityChanged`（`miui.systemui.plugin`） | 找到原生折叠面板后，在 `miui_ringer_btn_layout` 纵向按钮列顶部插入与静音按钮同形的白色横胶囊锁钮和 10dp 间隔 |
| `com.android.systemui` | `VolumePanelViewController.updateExpandedH` / `updateColumnH` / `updateVolumeColumnH` / `initAnimListener` | 展开时在媒体音量列后追加应用音量列、把原生列与列内滑块收窄到 48×172dp，收起时完整还原；每根应用列创建后立即绑定原生 `SeekBarAnimListener`，避免 detach/拖动时 NPE；三点按钮本身仍由系统处理 |
| `com.android.systemui` | `VolumePanelViewController.showH` / `updateExpandedH` + `MiuiRingerModeLayout.updateExpandedH` | 锁定时禁用原生媒体音量列的 `SeekBar`、置灰并消费触摸；展开时隐藏锁钮，收起时恢复 |
| `com.android.systemui` | `ExpandCollapseLinearLayout.onInterceptTouchEvent`（插件） | `ACTION_UP` 时识别列区横向轻滑（>42dp）并翻页，带滑出/滑入动画，不拦截纵向滑块拖动 |
| `com.android.systemui` | `AudioManager.setStreamVolume`（音量 UI 调用栈） | 锁定时阻止音量面板、媒体会话等 UI 路径写入媒体音量 |
| `system_server` | `AudioService.adjustStreamVolume` 重载 | 锁定时把所有 `STREAM_MUSIC` 调节方向改为 `ADJUST_SAME`，不再依赖 `FLAG_SHOW_UI` / `FLAG_FROM_KEY`，面板继续弹出但音量不变 |
| `system_server` | `AudioService.systemReady` | 标记系统框架进程已连接，并在处理音量键时限频（700ms）向 Provider 复核锁状态（避免陈旧锁定） |
| `system_server` | `MediaSessionRecord.adjustVolume` | 按 Android 16 的 8 参数签名解析 `direction` / `asSystemService`，覆盖媒体会话分发的硬件音量键路径 |

跨进程配置通过模块 App 的受限 `ConfigProvider`（`com.hyperos.volumecontrol.provider`）同步：仅允许模块自身、`UID 1000/0`、`com.android.systemui` 与 `android` 调用；配置变化通过 `ContentObserver` 通知 SystemUI 与 `system_server`。详细 Hook 说明见 [docs/HOOKS.md](docs/HOOKS.md)。

## 构建

本地构建需要 JDK 17 与 Android SDK（`platforms;android-36`、`build-tools;36.0.0`）：

```bash
./gradlew assembleDebug --no-daemon --stacktrace
```

Debug APK 输出：`app/build/outputs/apk/debug/app-debug.apk`。

正式签名 Release 通过环境变量（或 Gradle 属性）提供签名信息：

```bash
export ANDROID_KEYSTORE_FILE=/path/to/release.jks
export ANDROID_KEYSTORE_PASSWORD=...
export ANDROID_KEY_ALIAS=...
export ANDROID_KEY_PASSWORD=...
export REQUIRE_RELEASE_SIGNING=true
./gradlew assembleRelease --no-daemon --stacktrace
```

GitHub Actions：

- `.github/workflows/ci.yml`：`main` push / PR 自动构建 Debug APK 并上传 artifact。
- `.github/workflows/release.yml`：推送 `v*` 标签或手动触发，使用 Secrets（`ANDROID_KEYSTORE_BASE64`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD`）签名构建，校验非 Debug 证书、生成 `SHA256SUMS.txt` 并发布正式 GitHub Release。

## 权限与隐私

- 模块 App 仅申请 `MODIFY_AUDIO_SETTINGS` 权限，用于在 App 内锁定时读取当前媒体音量；**不申请网络权限**。
- 不收集、不上传任何数据；所有配置与应用音量记录都保存在模块 App 私有目录。
- `ConfigProvider` 已按调用 UID / 包名限制访问，其他应用无法读取或修改模块配置。
- 不修改系统分区、不覆盖系统 APK；卸载模块并在 LSPosed 中禁用后即完全恢复原生行为。

## 已知限制

- 适配基于 HyperOS 3.0.305 的 SystemUI `16.03.251211.r` 与 Android 16 AOSP `system_server` 签名；系统更新后类名 / 方法签名 / 资源 ID 变化可能导致 Hook 不生效，需要重新适配。
- 分应用音量依赖应用向系统上报 `AudioPlaybackConfiguration`；部分不遵循媒体会话 / 播放配置上报的应用可能无法出现在列表中。
- 分应用音量接口的调用方是 SystemUI 进程本身（其清单已声明 `MODIFY_AUDIO_ROUTING`、`MODIFY_AUDIO_SETTINGS`、`MODIFY_AUDIO_SETTINGS_PRIVILEGED`、`QUERY_AUDIO_STATE`、`STATUS_BAR_SERVICE` 等权限），因此不需要通过增加 LSPosed 作用域来“换调用身份”；若某个 ROM 版本在 `AudioService` 里额外校验播放器归属，只会在日志中表现为 `SecurityException`，此时应用列仍显示但音量回退到已保存值。
- HyperOS 的音量面板类位于动态加载的 `miui.systemui.plugin` 中，不是 SystemUI 主 APK 的 Compose `VolumeDialog`；模块通过该插件的类加载器定位 `MiuiVolumeDialogView` / `VolumePanelViewController`。极旧或极新的插件若改掉这些类和方法名，需要重新适配。
- 锁定只针对媒体流；通话音量、铃声音量、闹钟音量与其他音量不受锁定约束。
- 当前未提交至 LSPosed 官方模块仓库；请从本仓库 Releases 获取正式版本。

## 免责声明

本项目以 GPL-3.0 许可证开源，按“现状”提供，不附带任何明示或暗示的担保。使用本模块产生的任何风险由使用者自行承担；请自行评估设备与系统版本兼容性，并在需要时做好数据备份。

## 许可证

[GPL-3.0](LICENSE)