# 九头蛇（Dioxamine 增强版）

> **这是基于开源项目的社区二次开发版，不是官方原版。**
> 上游项目：[rhythmcache/Dioxamine](https://github.com/rhythmcache/Dioxamine)（Apache-2.0）。
> 本仓库由 [1248331222](https://github.com/1248331222) 维护，基于官方 v0.0.6 二次开发；
> 与官方项目及其作者没有隶属或背书关系。原项目名称、版权和许可证保留不变。

当前版本：**v0.0.42**（`versionCode 10042`）
包名：`io.github.rhythmcache.dioxamine.enhanced` · 固定 release 签名（v0.0.14 起）· 可与官方版并存安装。
中文名：**九头蛇**（英文/项目名仍保留 Dioxamine）。

## 主要增强

- **Fastboot 协议**：在官方 v0.0.6 基础上按 AOSP 语义补齐：`fastboot.exec` 参数化执行、普通 `flash` 按 AOSP 直接透传（逻辑分区 resize、AVB footer 搬移）、`flashFile`/`bootFile`、取消/暂存/`fetch`、设备连接管理；v0.0.37 新增 `flashall`/`update <zip>`（`android-info.txt` 校验、AOSP images 表、主/副槽、`super_empty.img` 动态分区、`update-super`/resize、fastbootd 自动重连）、boot 镜像重打包（`flash:raw`、`boot KERNEL [RAMDISK [SECOND]]`、`bootFile`，header v0-v4）与 `format[:fs[:size]]`、USB 读重试/端点 clear-halt。分块传输、raw→sparse/resparse、vbmeta flags 改写、逻辑分区 resize、响应粘包/半包重组与动态槽位解析均对齐 AOSP。
- **无线调试本机配对**：Android 11+ 仅通过通知栏输入配对码/端口，不再使用悬浮窗；支持 mDNS/本机端口探测、通知栏或插件自定义输入、配对后连接与断开。
- **压缩包 / OTA / ZIP**：原生识别并解压 ZIP/TAR/TGZ/Odin 等线刷包；解析/提取完整 OTA v2 `payload.bin`（REPLACE/BZ/XZ/ZSTD/ZERO/DISCARD，operation 级并行）；`payloadToSuper`/`superPack` 直接生成 liblp `super.img`（sparse/raw、校验）；`zipPack` 支持 store/deflate/auto、level 1–9、ZIP64、并行压缩、进度与取消。
- **创意工坊与插件**：内置天树刷机 v0.4.7（versionCode 29）；九头蛇工坊仓库与原版仓库可切换；已安装插件跨仓库检查更新并显示底部角标；`dioxamine.plugin.*` 插件自更新；插件后台运行与返回键选择；`dioxamine.ui` 主题/组件接口；离线插件文档弹窗。
- **Shell 窗口**：ADB Shell 改为多窗口管理页，支持本地 PTY Shell、应用内全屏窗口、最小化/后台运行、窗口自动打开与本地 Shell 的 `adb` 命令桥。
- **界面与交互**：液态玻璃底栏、玻璃切换条、磨砂卡片与蓝灰配色，覆盖工坊/ADB/Fastboot/scrcpy；插件圆形展开过渡，设置中可关闭玻璃效果。
- **性能与构建**：arm64 原生 liblzma 加速 XZ 解压；payload/zip 并行与 super 流式 SHA-256；投屏复用 scrcpy-server.jar；CI 合并为单次 Gradle 调用并启用缓存。
- **DSH 桥（可选）**：设置中开启后仅在 `127.0.0.1` 随机端口提供本地 HTTP RPC（随机 token 校验），支持 fastboot/archive/fs/adb 子集和实时进度，端口与 token 写入 `Download/DSH-Go/dioxamine-bridge.json` 供 DSH Go 自动发现。
- **插件 API 与内置内容**：`fs`、`archive`、`network`、权限/能力清单、参数化 Fastboot API；Flash Package 识别；插件安装入口支持本地文件与网络直链；内置包指纹更新。

## 安装

1. 从 [Releases](https://github.com/1248331222/Dioxamine/releases) 下载最新 APK（当前为 v0.0.42）。
2. 允许“安装未知应用”后安装。
3. 官方版与增强版包名不同，可并存；增强版之间的覆盖升级必须使用同一签名。

## 文档

- [增强版文档索引](docs/enhanced/README.md)
- [创意工坊开发文档 v0.0.42 完整版](docs/enhanced/Dioxamine增强版插件开发文档-v0.0.42-完整版.md)
- [插件自更新 API](docs/src/plugins/api/plugin-update.md)
- [Manifest 规范](docs/src/plugins/manifest.md)
- [v0.0.42 发布说明](docs/enhanced/README-v0.0.42.md)
- [历史版本与发布记录](https://github.com/1248331222/Dioxamine/releases)
- [上游官方仓库](https://github.com/rhythmcache/Dioxamine)

## 软件更新

设置 → 关于 → 检查更新 会查询本仓库的 GitHub Releases 最新版本，并打开 APK 下载链接。
发布 Release 时需使用固定 release keystore 签名；同一签名才能覆盖升级。
v0.0.14 起使用固定 release 签名，旧的 debug 签名版本首次需要卸载后重装一次；v0.0.41 可直接升级到 v0.0.42。

## 构建

环境要求：

- JDK 17
- Android SDK：`compileSdk 37`（`platforms;android-37.0`）
- Build-Tools：`37.0.0`
- Android NDK：`29.0.14206865`
- Git 子模块：`scrcpy`

```bash
git submodule update --init --recursive
./gradlew :app:testDebugUnitTest :app:assembleDebug --no-daemon
```

> 在 ARM64 Linux（如 Termux proot Ubuntu）上，Gradle 自带的 x86_64 aapt2 无法运行。
> 可执行 `bash scripts/fetch-aapt2-arm64.sh` 下载 Termux 原生 aapt2；`gradlew` 会在 ARM64 上自动检测并使用它。
> 已有预编译 `scrcpy-server.jar`、`dxls` 时，也可用
> `-x buildScrcpyServer -x buildDxlsNative` 跳过原生构建（仅本地开发加速）。
>
> 更新当前插件开发文档后，运行 `python3 scripts/render-plugin-docs.py` 重新生成 APK 内置的
> HTML 与纯文本（需要 `markdown` 和 `beautifulsoup4`）。构建时还会自动同步 Markdown 源。

## 云构建与发布

仓库已配置 GitHub Actions：

- 推送到 `main` 会运行 `.github/workflows/build_debug.yml`，构建 debug 和 release APK，
  并上传到 Actions 的构建产物。
- 发布：Actions → Release → Run workflow，`ref` 填 `main`。工作流会构建 release APK、
  创建 `vX.Y.Z` 标签并创建 GitHub Release。
- Release 签名需要以下 Actions Secrets（已配置）：
  - `ANDROID_KEYSTORE_BASE64`
  - `ANDROID_KEYSTORE_PASSWORD`
  - `ANDROID_KEY_ALIAS`
  - `ANDROID_KEY_PASSWORD`
- 签名密钥由维护者离线保管，不要提交到仓库。更换签名后，旧签名版本需要卸载重装一次。

## 许可证与致谢

本项目基于 [rhythmcache/Dioxamine](https://github.com/rhythmcache/Dioxamine)，遵循 Apache License 2.0。
上游版权、第三方组件许可见 [LICENSE](LICENSE) 与 [NOTICE](NOTICE)。
