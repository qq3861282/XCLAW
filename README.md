# XCLAW

电商运营小牛马，做点简单分享。

An e-commerce operator sharing a few practical things.

**XCLAW 基于 ApkClaw 二次开发。原项目的 Android 应用、无障碍工具和通道框架构成本项目的基础，感谢原作者与贡献者。**

**XCLAW is derived from ApkClaw. Its Android app, accessibility tools, and channel framework form the foundation of this project. Thanks to the original authors and contributors.**

原项目 / Upstream — [apkclaw-team/ApkClaw](https://github.com/apkclaw-team/ApkClaw)

## 项目思路 / The idea

用自然语言提出手机任务，让模型规划，通过 Android 无障碍执行动作，并把实际执行结果交回模型。XCLAW 在上游基础上增加手机本地 Claude Code 接入、持续任务、会话续接、结构化记忆、防重复执行和连接恢复等实现。

Describe a phone task in natural language, let the model plan, execute through Android accessibility, and return actual results to the model. XCLAW extends upstream with phone-local Claude Code integration, continuous tasks, conversation resume, structured memory, repetition guards, and connection recovery.

```text
用户 / User → 消息通道 / Messaging channel → XCLAW
                                              ↕
                              Claude Code CLI / Model API
                                              ↕
                          本机工具桥 / Local tool bridge
                                              ↕
                              Android accessibility
                                              ↕
                              执行结果 / Actual results
```

Claude Code 可运行在同一台手机的 Termux/Ubuntu 中。模型推理由使用者配置的远程 API 提供。也保留直接模型接口模式，支持厂商预设及自定义地址。

Claude Code can run in Termux/Ubuntu on the same phone. Model inference uses the remote API configured by the user. Direct model API mode is also available, with provider presets and custom endpoints.

## 二次开发内容 / Changes built on upstream

- 将 Claude Code CLI 接入本机 MCP 工具桥，动作结果返回规划器。
  Connect Claude Code CLI to a local MCP tool bridge and return action results to the planner.
- 保存任务截止时间、动作记录和去重状态，内部规划轮次可以交接同一逻辑任务。
  Persist task deadlines, action receipts, and deduplication state across planner segments.
- 飞书 PHONE_CLI 模式增加连续对话与会话恢复，任务与普通对话使用各自上下文。
  Add continuous conversations and session resume to Feishu PHONE_CLI mode, with separate task and chat contexts.
- 增加厂商配置、加密凭证、微信通道恢复与最终结果重试。
  Add provider settings, encrypted credentials, WeChat recovery, and final-result retries.
- 增加无障碍实际连接检查、前台服务恢复和短暂断线等待。
  Add live accessibility checks, foreground-service recovery, and bounded waits for brief disconnections.

实现细节与边界见 [架构说明 / Architecture](docs/ARCHITECTURE.md)。

See the implementation details and limits in [Architecture](docs/ARCHITECTURE.md).

## 构建 / Build

当前源码版本为 0.5.5。需要 JDK 17+、Android SDK 36.1 及 Gradle Wrapper 所指定的 Gradle。首次构建需要联网下载依赖。可使用 Android Studio 打开本目录并配置 SDK。

The source version is 0.5.5. Use JDK 17+, Android SDK 36.1, and the Gradle version specified by the wrapper. The first build downloads dependencies. Open this directory in Android Studio and configure the SDK.

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest
```

```sh
sh gradlew :app:assembleDebug :app:testDebugUnitTest
```

公开源码默认应用 ID 为 `io.github.qq3861282.xclaw`，构建产物位于 `app/build/outputs/apk/`，安装后先处于暂停状态。使用自己的签名配置发布正式版本。

The public source defaults to application ID `io.github.qq3861282.xclaw`. Build output is under `app/build/outputs/apk/`, and task reception starts paused. Use your own signing configuration for release builds.

## 使用 / Usage

1. 安装自行构建的 APK，按首页配置无障碍、通知、悬浮窗、电池白名单与文件权限。
   Install your built APK and configure accessibility, notifications, overlay, battery exemption, and file permissions.
2. 在设置中选择运行模式与模型厂商，填写自己的 API 地址、模型 ID 和密钥。
   Select the runtime and provider in Settings, then enter your own API endpoint, model ID, and key.
3. 使用手机 CLI 模式时，按 [运行环境说明](docs/RUNTIME.md) 配置 Termux/Ubuntu 与 Claude Code。
   For phone CLI mode, configure Termux/Ubuntu and Claude Code using [Runtime setup](docs/RUNTIME.md).
4. 配置自己的消息通道，准备好后开启接收任务。可从“打开系统设置”之类的简单任务开始。
   Configure your own messaging channel and enable task reception when ready. Start with a simple task such as opening system Settings.

小米手机还需要分别检查 XCLAW、Termux 的系统自启动开关和“无限制”省电策略。系统显示已授权与无障碍实际连接是两个不同状态。

On Xiaomi phones, check the system Autostart switch and No restrictions battery policy for both XCLAW and Termux. Granted accessibility permission and a live accessibility connection are distinct states.

## 开源范围与归属 / Scope and attribution

本仓库提供源码、通用示例和设计说明。使用者自行配置账号、模型凭证和通道。Claude Code、Termux、Ubuntu、Node.js 及各 SDK 按各自许可获取和使用。

This repository provides source code, general examples, and design documentation. Users configure their own accounts, model credentials, and channels. Obtain and use Claude Code, Termux, Ubuntu, Node.js, and SDKs under their respective licenses.

保留原项目 Apache 2.0 许可证。XCLAW 的派生修改沿用 Apache 2.0，归属说明见 [NOTICE](NOTICE)。

The original Apache 2.0 license is preserved. XCLAW derivative changes use Apache 2.0. See [NOTICE](NOTICE) for attribution.

模型可能判断错误，系统后台限制和网络故障也可能中断任务。当前实现提供持久状态、校验和恢复机制，长时间实机运行效果仍需按设备验证。

Models can make mistakes, and OS background restrictions or network failures can interrupt tasks. The implementation provides persistent state, validation, and recovery. Long-running behavior still needs device-specific verification.
