# XCLAW

**让安卓手机持续执行任务，按你设定的时长运行，或持续到你叫停。**

**Keep Android phone tasks running for the duration you request, or until you tell them to stop.**

XCLAW 是一款以**手机持续任务**为核心的 AI 安卓自动化工具。你可以通过聊天提出“在目标应用浏览两小时”或“一直浏览，直到我叫停”这样的目标。它围绕同一个任务持续查看屏幕、规划下一步、执行操作并记录结果，在任务中接收追加要求，结束时反馈完成或失败原因。

XCLAW is an AI automation tool for Android built around **continuous phone tasks**. Through chat, you can request goals such as “Browse the target app for two hours” or “Keep browsing until I tell you to stop.” It keeps observing, planning, acting, and recording results for the same task, accepts follow-up instructions during execution, and reports completion or the reason for failure.

**把真正的 Claude Code 装进安卓手机，让它通过 XCLAW 操作手机、持续完成任务。**

**Install the real Claude Code on an Android phone and let it control the phone and carry out continuous tasks through XCLAW.**

## Claude Code 就在手机里 / Claude Code runs on the phone

手机本地模式会将官方 Claude Code CLI 安装到同一台安卓手机的 Termux/Ubuntu 环境中。它在手机上运行，承接任务与会话，通过 XCLAW 的工具查看屏幕、打开应用、点击、滑动和输入文字，再根据实际执行结果决定下一步。

Phone-local mode installs the official Claude Code CLI in Termux/Ubuntu on the same Android phone. It runs on the phone, handles tasks and sessions, uses XCLAW tools to inspect the screen, open apps, tap, swipe, and type, then decides what to do next from the actual results.

安装配置完成后，可以通过消息通道向它发指令，日常使用无需打开 Claude Code 终端，也无需一直连接电脑。Claude Code 程序在手机本地运行，模型推理通过使用者配置的在线 API 完成，支持兼容的模型服务。

After setup, send instructions through a messaging channel. Everyday use does not require opening the Claude Code terminal or keeping a computer connected. The Claude Code program runs locally on the phone, while model inference uses the online API configured by the user, with compatible model services supported.

例如，发出“在目标应用浏览两小时”，手机里的 Claude Code 会通过 XCLAW 观察界面、调用手机工具，并在内部规划段交接后继续同一个任务。任务运行过程中仍可追加要求、查询状态或叫停。

For example, request “Browse the target app for two hours.” Claude Code on the phone uses XCLAW to observe the interface and call phone tools, continuing the same task across internal planning segments. You can add instructions, check status, or stop the task while it runs.

手机本地安装步骤见 [运行环境说明 / Runtime setup](docs/RUNTIME.md)。

See [Runtime setup](docs/RUNTIME.md) for phone-local installation steps.

## 核心用途：手机持续任务 / Core purpose: continuous phone tasks

- **按时间执行** — 将“两小时”等要求保存为任务截止时间，持续任务以用户设定的时间为目标。
  **Run for a requested duration** — Store requests such as “two hours” as a task deadline and continue toward that time target.
- **持续到叫停** — 支持的浏览任务可以一直运行，直到你发出停止指令。
  **Run until stopped** — Supported browsing tasks can keep running until you send a stop instruction.
- **跨轮次接着做** — 内部规划达到轮数限制时，接续同一逻辑任务，保留截止时间、任务事实和去重记录。
  **Continue across planning rounds** — When an internal planning segment reaches its turn limit, continue the same logical task with its deadline, facts, and deduplication records.
- **执行中追加要求** — 可以继续补充范围与偏好，也可以查询进度或直接叫停。
  **Adjust a running task** — Add scope or preference instructions, check progress, or stop the task during execution.
- **持续任务有反馈** — 接收任务后给出反馈，任务完成或无法继续时报告结果与原因。
  **Receive task feedback** — Receive acknowledgment when work is accepted and an outcome or explanation when it finishes or cannot continue.

例如，你可以发“浏览推荐内容两小时”，过程中补充“跳过已经看过的内容”，再用“状态”查询进度，或用“停止”提前结束。

For example, send “Browse recommended content for two hours,” then add “Skip content already viewed.” Use “状态” to check progress or “停止” to finish early.

持续执行依赖手机权限、可操作的界面、模型服务与网络。无法恢复的错误会结束任务并报告原因；长时间运行效果需在自己的设备和目标应用上验证。

Continuous execution depends on phone permissions, an accessible interface, the model service, and the network. Unrecoverable errors end the task with an explanation. Validate long-running behavior on your own device and target app.

电商运营小牛马，做点简单分享。

An e-commerce operator sharing a few practical things.

**XCLAW 基于 ApkClaw 二次开发。原项目的 Android 应用、无障碍工具和通道框架构成本项目的基础，感谢原作者与贡献者。**

**XCLAW is derived from ApkClaw. Its Android app, accessibility tools, and channel framework form the foundation of this project. Thanks to the original authors and contributors.**

原项目 / Upstream — [apkclaw-team/ApkClaw](https://github.com/apkclaw-team/ApkClaw)

## 能做什么 / What it can do

| 功能 / Feature | 使用体验 / What it means for you |
| --- | --- |
| 自然语言下达任务 / Natural-language tasks | 用聊天描述目标，由模型根据手机当前界面规划操作。 / Describe a goal in chat, and the model plans actions from the current phone screen. |
| 应用与界面操作 / App and screen control | 打开应用、点击、长按、滑动、输入文字、查找界面元素，以及返回和回到桌面。 / Open apps, tap, long-press, swipe, type, find on-screen elements, go back, and return home. |
| 屏幕读取与截图 / Screen reading and screenshots | 读取可访问的界面内容，结合截图理解当前页面。截图工具需要 Android 11+。 / Read accessible screen content and use screenshots to understand the page. The screenshot tool requires Android 11+. |
| 剪贴板与文件回传 / Clipboard and file return | 提供剪贴板读写和文件发送工具；文件回传取决于所选通道的支持。 / Tools can read or write the clipboard and send files, with file return depending on the selected channel. |
| 持续任务 / Continuous tasks | 支持浏览类任务按指定时长运行，或持续到用户叫停，并在任务中追加要求。 / Run browsing tasks for a requested duration or until you stop them, with follow-up instructions during the task. |
| 记忆与防重复 / Memory and repetition guards | 保存明确偏好、任务事实和访问记录，减少重复停留在同一内容、反复执行同一动作。 / Save explicit preferences, task facts, and visit records to reduce repeated content and actions. |
| 进度与完成反馈 / Progress and completion feedback | 通过通道接收任务、查询状态、停止任务，以及接收完成或失败反馈。 / Submit tasks, check status, stop work, and receive completion or failure reports through a channel. |
| 连续对话 / Ongoing conversations | 飞书的手机本地 Claude Code 模式支持承接前文继续交流，同时为手机执行任务保留独立上下文。 / Feishu with phone-local Claude Code supports follow-up conversations while keeping a separate context for phone tasks. |
| 模型选择 / Model choice | 提供 MiniMax、DeepSeek、Kimi Code、Anthropic 配置入口和自定义接口，具体可用模型由你的账号与运行模式决定。 / Configure MiniMax, DeepSeek, Kimi Code, Anthropic, or a custom endpoint. Available models depend on your account and runtime. |
| 异常处理 / Recovery | 识别无障碍断线、无进展和部分网络异常，在可恢复时重新观察并继续，无法继续时报告原因。 / Detect accessibility disconnections, stalled progress, and some network failures, then observe again and recover where possible or report why work cannot continue. |

## 可以怎样使用 / Example uses

- **日常手机操作** — 例如“打开系统设置，找到显示设置”。
  **Everyday phone tasks** — For example, “Open Settings and find the display settings.”
- **查找页面信息** — 例如“打开目标应用，找到页面中的某个选项，并告诉我结果”。
  **Find information on screen** — For example, “Open the target app, find this option on the page, and tell me the result.”
- **连续浏览内容** — 例如“在目标应用浏览推荐内容20分钟”，过程中可以补充“跳过已经看过的内容”。
  **Browse content over time** — For example, “Browse the recommendation feed in the target app for 20 minutes,” followed by “Skip content already viewed.”
- **聊天控制任务** — 任务执行中发送“状态”查询进度，发送“停止”结束任务。
  **Manage work through chat** — Send “状态” to check progress or “停止” to stop the task. Command recognition varies by language, so these Chinese commands provide a starting point.

这些是可尝试的通用指令示例。实际完成效果取决于模型能力、应用界面、手机权限和网络情况；复杂流程需要在自己的设备上验证。

These are general instructions to try. Results depend on the model, app interface, phone permissions, and network. Validate complex workflows on your own device.

## 通过什么控制手机 / How you send tasks

项目包含微信、飞书、钉钉、QQ Bot、Telegram 和 Discord 通道。使用者需要为选用的通道完成账号或机器人配置。不同通道的绑定方式与能力有所不同，连续对话目前以飞书 PHONE_CLI 模式为准。

The project includes WeChat, Feishu, DingTalk, QQ Bot, Telegram, and Discord channels. Set up the required account or bot for your chosen channel. Binding methods and capabilities differ. Ongoing conversation support currently applies to Feishu PHONE_CLI mode.

配置完成后的基本流程是“在聊天里发任务 → 手机执行 → 收到结果”。运行环境准备好后，手机可以独立执行，日常使用无需一直连接电脑或 ADB。

Once configured, the basic flow is “send a task in chat → the phone performs it → receive the result.” After runtime setup, the phone can execute independently without a continuous computer or ADB connection.

## 使用前准备 / What you need

- Android 9 或更高版本的手机，并授予首页所列权限。完整读屏效果受目标应用限制。
  An Android 9+ phone with the permissions listed on the home screen. Screen-reading coverage depends on the target app.
- 自己的模型 API 配置，模型请求通常会产生对应厂商费用。
  Your own model API configuration. Model requests may incur charges from your provider.
- 自己配置的消息通道，用于发送任务和接收反馈。
  A messaging channel you configure to send tasks and receive feedback.
- 选择手机本地 Claude Code 时，还需要 ARM64 手机与 Termux/Ubuntu 环境；也可选择直接模型接口模式。
  Phone-local Claude Code additionally requires an ARM64 phone and Termux/Ubuntu. Direct model API mode is also available.

具体配置步骤见下方“使用”。技术实现见 [架构说明 / Architecture](docs/ARCHITECTURE.md)。

See “Usage” below for setup steps and [Architecture](docs/ARCHITECTURE.md) for the technical design.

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

## 开源范围与归属 / Scope and attribution

本仓库提供源码、通用示例和设计说明。使用者自行配置账号、模型凭证和通道。Claude Code、Termux、Ubuntu、Node.js 及各 SDK 按各自许可获取和使用。

This repository provides source code, general examples, and design documentation. Users configure their own accounts, model credentials, and channels. Obtain and use Claude Code, Termux, Ubuntu, Node.js, and SDKs under their respective licenses.

保留原项目 Apache 2.0 许可证。XCLAW 的派生修改沿用 Apache 2.0，归属说明见 [NOTICE](NOTICE)。

The original Apache 2.0 license is preserved. XCLAW derivative changes use Apache 2.0. See [NOTICE](NOTICE) for attribution.

模型可能判断错误，系统后台限制和网络故障也可能中断任务。当前实现提供持久状态、校验和恢复机制，长时间实机运行效果仍需按设备验证。

Models can make mistakes, and OS background restrictions or network failures can interrupt tasks. The implementation provides persistent state, validation, and recovery. Long-running behavior still needs device-specific verification.
