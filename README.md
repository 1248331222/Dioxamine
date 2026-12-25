# 九头蛇（Dioxamine 增强版）

> **这是基于开源项目的社区二次开发版，不是官方原版。**
> 上游项目：[rhythmcache/Dioxamine](https://github.com/rhythmcache/Dioxamine)（Apache-2.0）。
> 本仓库由 [1248331222](https://github.com/1248331222) 维护，基于官方 v0.0.6 二次开发；
> 与官方项目及其作者没有隶属或背书关系。原项目名称、版权和许可证保留不变。

当前版本：**v0.0.37**（`versionCode 10037`）
包名：`io.github.rhythmcache.dioxamine.enhanced` · 固定 release 签名（v0.0.14 起）· 可与官方版并存安装。
中文名：**九头蛇**（英文/项目名仍保留 Dioxamine）。

## 主要增强

- **无线调试本机配对**：仅通知栏输入配对码/端口，不再使用悬浮窗；支持 mDNS/本机端口探测和自动连接。
- **Fastboot 增强**：`-S`/`maxChunkSize` 分块、`flashFile`/`bootFile`、`exec` 参数化执行、取消、结构化结果、vbmeta flags 改写、设备连接管理；v0.0.16 起 USB 批量传输对齐 AOSP，大文件长超时/可取消，raw 镜像流式分片，sparse 重分片边界与 CRC 校验对齐，verity flags 仅作用于 vbmeta（必要时 boot）且不复制整份镜像。
- **OTA payload / super 打包**：v0.0.17 起原生解析和提取 OTA `payload.bin`（v2 完整 payload，支持 REPLACE/BZ/XZ/ZSTD/ZERO/DISCARD），并按 liblp 格式生成 `super.img`（默认 1 MiB 对齐、6 份 metadata、sparse/raw 输出）。
- **原生 ZIP 打包**：v0.0.18 起新增 `dioxamine.archive.zipPack`，支持 store/deflate、level 1–9、递归目录、ZIP64、进度与取消。
- **创意工坊**：v0.0.18 将底部 tab 及用户可见的“插件”文案更名为“创意工坊”，配有原创“创意”图标，8 种语言同步。
- **并行加速**：v0.0.19 为 `payloadExtract` 和 `zipPack` 增加自动并行（最多 4 线程），`zipPack` 默认 deflate level 1 速度优先；可用 `threads` 显式控制。
- **super 校验修复**：v0.0.20 修复 sparse 输出校验大于 1MB 镜像时读取偏移错误，`verify: true` 不再误报 `INVALID_SUPER: Data mismatch`。
- **大分区并行**：v0.0.21 将 `payloadExtract` 的并行粒度从分区扩展到 operation，单个大分区内的多个 operation 也能用满最多 4 线程。
- **创意工坊界面**：v0.0.22 移除工坊页与插件页顶部标题栏，插件返回时可后台运行，无线配对始终保留“打开开发者选项”。
- **插件返回键**：v0.0.23 第一次按返回键就弹出“后台运行 / 退出插件 / 取消”选择，取消不计数。
- **插件后台运行修复**：v0.0.26 拆分插件宿主与工坊列表，后台插件切 tab 不再销毁，页面不再残留，恢复三次强制退出。
- **整屏覆盖与多后台**：v0.0.27 前台插件整屏不透明覆盖，取消三次强退回到单弹窗，支持多个插件后台运行。
- **液态玻璃底栏与配色**：v0.0.28 新增液态玻璃底栏（Kyant0/AndroidLiquidGlass，Apache-2.0）及蓝灰配色，设置中可关闭。
- **更多玻璃切换条与磨砂卡片**：v0.0.29 工坊、ADB、Fastboot、scrcpy 顶部切换条改为同款玻璃，卡片统一为磨砂样式，插件以圆形展开方式进入和退出。
- **插件界面接口**：v0.0.30 新增按需调用的 `dioxamine.ui`，插件可使用与应用一致的卡片、按钮、标签栏样式；内部页面卡片与对话框背景模糊同步适配。
- **九头蛇工坊仓库**：v0.0.31 新增专为九头蛇增强版制作的插件仓库，仓库页可在原版仓库与九头蛇工坊之间切换。
- **Fastboot 对齐 AOSP**：v0.0.32 无 max-download-size 时直接发送原镜像；逻辑分区按展开大小单次 resize；raw 镜像 AVB footer 搬移；fetch 按 max-fetch-size/partition-size 分块；vbmeta 按 EndsWith 匹配且仅对低字节 OR flags；Fastboot over TCP 读超时。并修复无线自配对通知栏输入配对码不出现的问题。
- **Fastboot 协议再对齐 AOSP**：v0.0.36 响应读取支持粘包/半包重组，`getvar` 兼容 `INFO` 返回；`--slot` 按设备 `has-slot`/`current-slot`/`slot-count` 动态解析（含 `--slot=other`、`--set-active=other`、`-w` 增加擦除 `metadata`）；刷写前检查分区存在性、大小与 fastbootd 门控（`PARTITION_NOT_FOUND`/`IMAGE_TOO_LARGE`/`FASTBOOTD_REQUIRED`，`--force` 跳过大小检查）；移除 raw 流式采样捷径，按 libsparse 规则转 sparse 后 resparse；UI 刷写新增槽位/强制/verity 选项与取消按钮；UI、插件桥、DSH 共用 fastboot 操作锁。
- **Fastboot 全量补齐**：v0.0.37 新增 `flashall`/`update <zip>`（`android-info.txt` 校验、AOSP images 表、主/副槽、`super_empty.img` 动态分区、`update-super`/resize、fastbootd 自动重连）、boot 镜像重打包（`flash:raw`、`boot KERNEL [RAMDISK [SECOND]]`、`bootFile` 的 `base/cmdline/dtb/ramdisk`，header v0-v4）、`format[:fs[:size]]`（`mke2fs`/`make_f2fs`，缺失时报 `FORMAT_UNSUPPORTED`）、USB 读重试与端点 clear-halt；`flash` 无文件名复用已 stage 镜像，`boot` 无参数启动已 stage 镜像，`fetch` 输出文件改为必填；新增错误码 `ANDROID_INFO_MISMATCH`/`ZIP_INVALID`/`BOOT_IMAGE_INVALID`/`FORMAT_UNSUPPORTED`。
- **性能与原生解码**：v0.0.33 接入 arm64 原生 liblzma（XZ 解压约 1.5x，其余 ABI 自动回退纯 Java）；super 打包改为写入时流式计算 SHA-256 并复用校验缓冲；payload 分区校验并行化；投屏复用已推送的 scrcpy-server.jar 并缩短固定等待；CI 合并为单次 Gradle 调用并启用构建缓存。
- **宿主性能优化**：v0.0.34 新增 `archive.payloadToSuper`，逻辑分区从 payload 直接流式写入 `super.img`，不再落地中间 `.img`；压缩 ZIP 内 `payload.bin` 先解压到宿主私有临时文件再并行提取（`payloadInspect` 返回 `payloadCompression`/`payloadStored`，能力声明 `payloadCompressedZip`）；`zipPack` 支持 `compression: "auto"`（疑似不可压缩文件用 store）；进度阶段新增 `preparingPayload`。
- **DSH 桥**：v0.0.35 设置新增「暴露执行接口（DSH 桥）」开关，默认关闭；开启后启动 `dataSync` 前台服务，仅绑定 `127.0.0.1` 随机端口并用随机 token 校验，提供 `/ping`、`/jobs`、`/jobs/{id}` 本地 HTTP RPC；端口与 token 写入 `Download/DSH-Go/dioxamine-bridge.json` 供 DSH Go 自动发现；支持 fastboot（getvar/raw/flashFile/bootFile/erase/setActiveSlot/reboot）、archive inspect/extract、fs readText/stat、adb bootCheck，作业串行执行并返回实时进度；设置页显示当前端口，可选空闲自动关闭。底层通过共享 `DioxOps` 与插件桥复用，未重写 USB 协议。
- **工坊插件更新提示**：v0.0.34 已安装插件会对比九头蛇工坊与原版仓库索引显示更新行（按最高 versionCode，平手九头蛇优先），底部创意工坊 tab 显示可更新数量角标；进入工坊自动刷新过期 feed（30 分钟）并保留手动刷新；更新安装前如有新增权限会弹窗确认。
- **插件 API 扩展**：`fs`、`archive`、`network`、权限与能力清单、Fastboot 参数化 API。
- **插件自更新 API**：`dioxamine.plugin.*`，支持 http/https、file://、content:// 和本机路径更新源；安装前宿主确认。
- **Flash Package 检查**：识别、列出和检查常见线刷包结构。
- **内置插件**：天树刷机 v0.4.3（versionCode 25），首次启动自动导入，权限仍由用户逐项授权。
- **应用内插件文档**：插件页“插件文档”改为离线弹窗，支持全文复制和导出纯文本。
- **插件安装入口**：插件页“插件安装”按钮向上展开“从本地文件安装”和“从网络直链安装”两种方式。
- 其它：仅通知栏无线配对、内置包指纹更新、Fastboot 取消与流式输出等。

## 安装

1. 从 [Releases](https://github.com/1248331222/Dioxamine/releases) 下载最新 APK（当前为 v0.0.37）。
2. 允许“安装未知应用”后安装。
3. 官方版与增强版包名不同，可并存；增强版之间的覆盖升级必须使用同一签名。

## 文档

- [增强版文档索引](docs/enhanced/README.md)
- [创意工坊开发文档 v0.0.37 完整版](docs/enhanced/Dioxamine增强版插件开发文档-v0.0.37-完整版.md)
- [插件自更新 API](docs/src/plugins/api/plugin-update.md)
- [Manifest 规范](docs/src/plugins/manifest.md)
- [v0.0.37 发布说明](docs/enhanced/README-v0.0.37.md)
- [v0.0.36 发布说明](docs/enhanced/README-v0.0.36.md)
- [v0.0.35 发布说明](docs/enhanced/README-v0.0.35.md)
- [v0.0.34 发布说明](docs/enhanced/README-v0.0.34.md)
- [v0.0.33 发布说明](docs/enhanced/README-v0.0.33.md)
- [v0.0.32 发布说明](docs/enhanced/README-v0.0.32.md)
- [上游官方 README（参考）](docs/upstream/README.md)

## 软件更新

设置 → 关于 → 检查更新 会查询本仓库的 GitHub Releases 最新版本，并打开 APK 下载链接。
发布 Release 时需使用固定 release keystore 签名；同一签名才能覆盖升级。
v0.0.14 起使用固定 release 签名，旧的 debug 签名版本首次需要卸载后重装一次；v0.0.36 可直接升级到 v0.0.37。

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
