# 贡献指南

感谢你愿意改进 **HyperOS VolumeControl**。

## 开始之前

- 本项目面向 HyperOS 3（Android 16）与 LSPosed API 102；提交代码前请确认改动与当前兼容性目标一致，并说明测试所用系统版本、设备型号与 SystemUI 版本。
- 如果是 Bug 报告或功能建议，请优先使用 [Issues](https://github.com/54875644/HyperOS-VolumeControl/issues) 中对应模板；不要在 Issue 中粘贴签名密钥、账号令牌、设备序列号等敏感信息。
- 本项目遵循 [GPL-3.0](LICENSE)；提交贡献即表示你同意以相同许可证发布。

## 开发环境

- JDK 17
- Android SDK Platform 36、Build-Tools 36.0.0
- Gradle Wrapper 8.13 / Android Gradle Plugin 8.12.3

```bash
./gradlew assembleDebug --no-daemon --stacktrace
```

## 代码约定

- 仅使用 Android Framework 原生 View，不新增 AndroidX 运行时依赖；Hook 侧代码通过反射访问宿主类，所有 Hook 安装与实现必须包裹在 `ExceptionMode.PROTECTIVE` 与异常保护中。
- 不修改系统分区、不打包 libxposed API、不引入网络权限。
- 分应用音量必须调用系统原生接口，不实现自定义音频引擎或混音器。
- 涉及 SystemUI / `system_server` 的 Hook 变更，请同步更新 [docs/HOOKS.md](docs/HOOKS.md)。
- 提交前请确保 `./gradlew assembleDebug` 通过；不要提交 keystore、`local.properties`、Gradle 构建目录或任何密钥文件。

## 提交 Pull Request

1. 从 `main` 创建分支（如 `feat/xxx`、`fix/xxx`）。
2. 保持提交信息清晰，说明改动目的与影响范围。
3. 如改动用户可见行为，请在 `CHANGELOG.md` 中补充条目。
4. 在 PR 描述中写明验证方式：已在哪些系统 / 设备版本上测试，未测试部分请明确标注。