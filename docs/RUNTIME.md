# 手机运行环境 / Phone runtime setup

Claude Code 模式面向 ARM64 安卓手机，Android 应用最低支持 Android9。请安装 Termux 官方发行版，打开一次以完成初始化，然后在 Termux 中配置运行环境。

Claude Code mode targets ARM64 Android phones. The Android app supports Android9+. Install an official Termux release, open it once to initialize it, and configure the runtime in Termux.

Termux — https://github.com/termux/termux-app

以下为本源码对应的固定版本，升级应另外验证。

The versions below match this source release. Validate upgrades separately.

```sh
pkg update
pkg install python proot
python -m pip install --no-deps proot-distro==5.10.3
proot-distro install ubuntu:24.04 --name ubuntu
mkdir -p ~/.termux
# 在现有 termux.properties 中设置此项，避免重复配置。
# Set this entry in termux.properties, avoiding duplicate entries.
printf '\nallow-external-apps=true\n' >> ~/.termux/termux.properties
proot-distro login ubuntu
```

在 Ubuntu 中安装 Node.js 和 Claude Code。下载 Node 后校验 SHA256，再解压至 `/usr/local`。

Inside Ubuntu, install Node.js and Claude Code. Verify the Node download before extracting it into `/usr/local`.

```sh
apt-get update
apt-get install -y ca-certificates curl xz-utils
curl -fL -o /tmp/node.tar.xz https://nodejs.org/dist/v24.22.1/node-v24.22.1-linux-arm64.tar.xz
echo 'dbabf7a1cbf947e6059ffad2c27b80041db97dea1e553b62afdee7f13fca336e  /tmp/node.tar.xz' | sha256sum -c -
tar -xJf /tmp/node.tar.xz -C /usr/local --strip-components=1
npm install -g @anthropic-ai/claude-code@2.1.319
mkdir -p /root/apkclaw-phone
chmod 700 /root/apkclaw-phone
node --version
claude --version
exit
```

在 XCLAW 模型设置中选择手机本地 Claude Code，填写自己的模型接口配置。授予 XCLAW 运行 Termux 命令的权限。小米手机还需在系统应用信息中为两个应用开启自启动、允许关联启动，并分别设置无限制省电策略。回到 XCLAW 确认无障碍实际连接后，再开启接收任务。

In XCLAW model settings, select phone-local Claude Code and enter your own model API configuration. Grant XCLAW permission to run Termux commands. On Xiaomi phones, enable autostart and cross-app launch permissions for the two apps, and set each battery policy to No restrictions. Return to XCLAW, verify the accessibility connection, and then enable task reception.

`tools/` 内保留了 ADB、运行环境版本检查、文件校验和预先准备的离线环境安装工具。离线脚本依赖使用者自行准备并符合 `phone-runtime.json` 的三个归档文件，仓库不提供这些归档。在线安装可使用上面的 Termux 命令。

`tools/` includes ADB helpers, runtime version checks, checksum validation, and installers for prepared offline runtimes. Offline scripts require users to supply the three archives matching `phone-runtime.json`. Those archives are not distributed here. The Termux commands above provide an online setup path.

直接模型接口模式可在设置中选择，无需上述 CLI 环境。

Direct model API mode can be selected in Settings without the CLI runtime above.
