# 架构与实现 / Architecture and implementation

XCLAW 基于 ApkClaw 的 Android 应用、工具和通道框架二次开发。上游见 https://github.com/apkclaw-team/ApkClaw 。下面说明派生实现的运行思路。

XCLAW derives from ApkClaw's Android app, tools, and channel framework. Upstream is https://github.com/apkclaw-team/ApkClaw . This document describes the derivative runtime design.

## 规划与执行 / Planning and execution

`agent/runtime` 管理任务状态、目标、截止时间和执行循环。每次决策使用当前屏幕、当前任务事实和最近动作结果。动作执行前校验任务控制权与屏幕状态，执行后重新观察并保存结果。一个执行器持有手机控制权。

`agent/runtime` manages task state, goals, deadlines, and execution. Each decision uses the current screen, task facts, and recent action results. Before execution, the runtime checks task ownership and screen state. After execution, it observes and records the outcome. One executor owns phone control.

`assets/phone-cli` 包含 CLI 控制器与 MCP 桥。APK 通过 Termux RUN_COMMAND 启动 CLI，本机桥使用 loopback 地址和每次任务生成的凭证。模型流量由配置决定，密钥保存在应用加密配置中。

`assets/phone-cli` contains the CLI controller and MCP bridge. The APK starts the CLI through Termux RUN_COMMAND. The local bridge uses loopback and a per-task credential. Model traffic follows the configured provider, with keys held in encrypted app settings.

## 持续任务与反馈 / Continuous tasks and feedback

用户时长保存为截止时间。内部规划段到达轮次限制时，运行时可交接同一个逻辑任务。任务状态、去重记录和截止时间跨规划段保留。结果未知的动作不自动重放。停止命令撤销当前规划器的工具访问。

User durations become deadlines. When a planner segment reaches its internal turn limit, the runtime can hand off the same logical task. Task state, deduplication records, and deadlines survive that handoff. Actions with unknown outcomes are not automatically replayed. Stop commands revoke tool access from the current planner.

接受任务与最终结果通过通道回传。微信有最终结果持久化重试。普通对话的会话续接目前在飞书 PHONE_CLI 模式实现，不能将其他通道视为具有相同能力。

Channels return task acceptance and final outcomes. WeChat has persistent retries for final results. Conversational session resume is implemented for Feishu PHONE_CLI mode, and other channels do not automatically have equivalent behavior.

## 记忆 / Memory

任务仓库使用 SQLite 保存任务、事实、用户指导和执行记录。内容访问账本保存去重状态，应用实例选择单独保存。飞书对话保留会话指针、近期消息和摘要，CLI 记录留在 Termux 私有目录中。摘要和有限历史不能保证逐字永久记忆。

SQLite stores tasks, facts, user guidance, and execution records. Visit ledgers persist deduplication state, with separate app-instance preferences. Feishu conversations retain session pointers, recent messages, and summaries. CLI transcripts remain in Termux private storage. Summaries and bounded history do not provide permanent verbatim memory.

## 连接恢复 / Connection recovery

`ClawAccessibilityService`、`AccessibilityHealth` 和前台服务检查实际无障碍连接。短暂断线最多等待45秒，恢复后重新观察。手动关闭权限会停止执行。应用进程退出、系统强制停止、锁屏和厂商后台管理的行为各不相同。

`ClawAccessibilityService`, `AccessibilityHealth`, and the foreground service check the live accessibility connection. A brief disconnection is allowed up to45 seconds, followed by a fresh observation after recovery. Manually disabling permission stops execution. Process termination, OS force-stop, lock screens, and vendor background management behave differently.

## 验证 / Verification

```sh
sh gradlew :app:testDebugUnitTest
node --test tools/test-phone-mcp.mjs tools/test-provider-runtime.mjs
```

单元测试与模拟桥测试覆盖状态和协议逻辑。实机连续运行、消息通道到达和厂商后台行为需要另行验证，公开文档不附带个人手机记录。

Unit and mock-bridge tests cover state and protocol logic. Device endurance, message delivery, and vendor background behavior need separate verification. Public documentation does not include personal phone records.
