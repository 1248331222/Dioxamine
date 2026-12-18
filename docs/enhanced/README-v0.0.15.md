# Dioxamine 增强版 v0.0.15（应用内插件文档弹窗）

包名：`io.github.rhythmcache.dioxamine.enhanced` · versionName `0.0.15` · versionCode `10015`
基于官方 v0.0.6 + 之前全部增强补丁，使用固定 release 签名，**未在真机上验证无线配对、插件自更新和插件文档弹窗**。

## v0.0.15 变更

- **插件页“插件文档”改为应用内弹窗**：不再跳转浏览器，离线展示完整 v0.0.15
  插件开发文档；保留原有“有关插件的说明，请参阅插件文档”入口文案。
- 弹窗支持**关闭、全文复制、导出纯文本**三个按钮；按返回键或点击弹窗外部也可关闭。
- 文档显示使用 APK 内置的离线 HTML，适配应用深浅色主题；禁止 WebView 加载网络资源。
- “全文复制”和“导出”使用渲染后的纯文本，导出格式为 `.txt`，通过系统文件选择器保存。
- 内置文档由仓库 `docs/enhanced/` 的 Markdown 生成；新增
  `scripts/render-plugin-docs.py` 和资源一致性单测，防止更新文档后忘记同步。
- 签名不变：固定 release 签名与 v0.0.14 相同，v0.0.14 可直接覆盖升级到 v0.0.15。

## v0.0.14 变更

- **应用更新源切换到增强版仓库**：`GITHUB_RELEASES_API_URL` 改为
  `https://api.github.com/repos/1248331222/Dioxamine/releases/latest`；
  源代码、文档链接也改到增强版仓库。
- **GitHub Actions 云构建修复**：`platforms;android-37.0`、`build-tools;37.0.0`，
  与 `compileSdk 37` 匹配；release 构建使用固定 release keystore。
- 新增固定 release 签名（GitHub Secrets 已配置），用于后续稳定的覆盖升级。
- Release 工作流改为 Ubuntu，自动创建 `vX.Y.Z` 标签和 GitHub Release。
- **签名切换说明**：v0.0.13 及更早版本是本地 debug 签名，不能直接升级到
  release 签名版本；首次安装 v0.0.14 需要卸载旧版后重新安装一次。之后同签名
  版本可以正常覆盖升级。

## v0.0.13 变更

- 重新内置 **天树刷机 v0.2.5（versionCode 7）**，替换原内置的 v0.2.3。
- 内置包资源更新后，已安装 v0.2.3 的用户升级 App 时，`BundledPluginSeeder`
  会按新 zip 的 SHA-256 检测并自动升级到 v0.2.5；卸载记录与「不重复安装」
  语义保持不变。
- 宿主 API（插件自更新、无线配对、Fastboot 等）本版无代码变更。
- 天树刷机 v0.2.5 仍未接入 `dioxamine.plugin.*` 自更新入口，也没有
  `updateJson`；插件内更新按钮仍需插件侧补充。

## v0.0.12 变更

- 新增插件自更新 API：`dioxamine.plugin.getInfo()`、`checkUpdate()`、
  `installUpdate()`、`cancelUpdate()`，只允许当前插件更新自己。
- 更新源支持 `http://`、`https://`、`file://`、`content://` 和绝对本机路径；
  更新 JSON 的 `download` 可为绝对地址，也可为相对更新源的路径。
- 更新 JSON 可选 `sha256`（64 位小写十六进制），下载后宿主会校验。
- 自更新需要插件声明 `common: ["network"]`；每次安装前宿主弹出确认框，
  显示当前版本、新版本、下载地址和新增权限。
- 安装沿用 `PluginInstaller` 的 ZIP 路径穿越/大小/条目限制和失败回退；
  安装成功后提示并退出插件页，重新打开即新版本。
- 再次内置 **天树刷机 v0.2.3（versionCode 5）**；内置包资源已更新。
- 插件页的自动更新检查也支持本机/content 更新源（此前仅 http/https）。

## v0.0.11 变更

- 内置 **天树刷机** 插件（`io.github.tianshu.flash` v0.2.2，来自用户提供的
  `天树刷机-plugin.zip`）。APK 内原样打包该 zip，首次启动时由
  `BundledPluginSeeder` 自动导入到普通插件目录。
- 内置插件权限不会被自动授予：首次使用时仍按原有流程逐项确认
  `shell`、`storage`、`archive`、`network`、`fastboot`。
- 用户仍可在插件页正常卸载；内置标记记录已处理 zip 的 SHA-256，卸载后不会
  每次启动都强制重装；只有 App 更新携带了不同的内置 zip 才会再次导入。
- 若用户已安装同版本或更新版本，内置包不会降级覆盖。
- 同一 zip 只处理一次，不会每次启动都重复导入。

## v0.0.10 变更

- **彻底移除悬浮窗配对方式，只保留通知栏方式**：不再创建悬浮窗，不声明
  `SYSTEM_ALERT_WINDOW`，不申请「显示在其他应用上层」，也不读取开发者选项
  「允许在“设置”上重叠显示」。Android 11+ 设置页默认隐藏第三方悬浮窗，
  用户已确认悬浮窗无法在设置页可靠显示。
- 通知栏保留两种 RemoteInput 动作：
  - 「输入配对码」：6 位配对码；
  - 「输入配对端口」：端口未探测到时显示。
  进入系统配对弹窗后，下拉通知栏输入即可，不切回 App。
- 保留通知栏失败/成功状态显示；成功、失败、取消后自动清理通知。
- 自连界面只申请通知权限，不再显示悬浮窗/模式选择。
- 插件 API 同步收紧：
  - `wireless.status()` 不再返回 `overlayPermission`、`settingsOverlayAllowed`；
  - `startSession(options)` 不再接受 `mode`，返回 `inputMethod: "notification"`；
  - `requestPermissions({ notification, timeoutMs })` 只处理通知权限；
  - `getHostCapabilities().wireless` 不再包含 `overlay` 字段；
  - `mode: "overlay"` / `overlay: true` 已移除；旧插件若仍传入会在 JS 层被忽略，
    原生接口不再接受。
- 原有二维码/手动配对连接其他手机的流程不变。

## v0.0.8 功能

### 本机无线调试配对
- ADB 顶栏新增「本机无线调试配对」按钮（Wi-Fi 图标），用于手机连接自己的
  无线调试服务，不改变连接其他手机（配对码/二维码）的原有流程。
- 新增短时前台服务 `AdbPairingService`（`specialUse` 类型），提供：
  - 通知栏 RemoteInput 输入 6 位配对码；端口未探测到时另有「输入配对端口」动作。
  - 「打开无线调试」「取消」和结果通知（成功/失败/超时自动消失）。
- 「打开无线调试」跳转开发者选项页；系统「使用配对码配对设备」弹窗仍需用户
  手动打开。**离开该弹窗或配对码超时仍会失效，本版无法延长期限**，只是让用户
  不用切回 Dioxamine 输入，避免弹窗被销毁。
- 端口自动探测顺序：mDNS `_adb-tls-pairing._tcp` / `_adb-tls-connect._tcp`、
  本机 `service.adb.tls.port`、`service.adb.tcp.port`、5555、5557–5585；
  只探测已发现的端口，不做全端口扫描。
- 配对成功后自动连接本机 `127.0.0.1` 连接端口；未探测到端口时界面提供
  手动输入连接端口。配对会话默认 120 秒超时。
- 配对码只保存在内存中的会话里，不写日志、不落盘。

### 权限与清单
- v0.0.10 起不再声明 `SYSTEM_ALERT_WINDOW`；保留 `FOREGROUND_SERVICE_SPECIAL_USE`。
- Android 14+ 配对服务使用 `foregroundServiceType="specialUse"`。
- 原有 `dataSync` 前台保活服务不变。

### 插件 API
新增插件权限：`permissions.common: ["wireless"]`（不再借用 `shell`）。

`dioxamine.adb.wireless` 方法：
- `status()`：通知权限、本机 Wi-Fi IP、localhost 连接状态、端口。
- `discoverPorts(options?)` / `discoverPairing(options?)`：mDNS + 本机端口探测，
  候选带 `isSelf`。
- `startSession(options)`：启动通知栏交互配对会话（无 `mode` 参数）。
- `submitCode(sessionId, code, port?)`：插件自定义界面提交配对码。
- `submitPort(port)`：配对码已由通知栏提交后，只补配对端口。
- `getSession(sessionId?)`、`waitSession(sessionId, options)`、
  `cancelSession(sessionId?)`。
- `pair(options)`：不带 UI 的直接配对，需要插件自己提供 host/port/code。
- `connect(options?)`、`disconnect(id?)`。
- `openSettings()`、`requestPermissions({notification, timeoutMs})`。
- `getHostCapabilities().wireless` 新增完整能力矩阵。

安全规则：
- 自连（不传 host 或传回环地址）只使用 `isSelf` 的端口候选，不会误连其他手机。
- 显式传其他 host 时仅匹配该 host 的 mDNS 结果，不使用本机端口兜底。
- 配对码不写日志、不持久化。

## 验证

- `./gradlew :app:testDebugUnitTest :app:assembleDebug -x buildDxlsNative -x buildScrcpyServer --offline`
  成功，155 个 JVM 单测全部通过（含新增的 `PluginDocsAssetsTest`）。
- APK SHA-256：`e307933445ff814f6425185a6bea67b3e713ebb92c34810de9722849f464a7db`
- GitHub Release：[v0.0.15](https://github.com/1248331222/Dioxamine/releases/tag/v0.0.15)
- GitHub Actions `Release` 工作流成功，已创建 `v0.0.15` 标签与 Release；`CI Build` 配置沿用 v0.0.14 已验证的版本。
- release APK 使用固定 release keystore 签名（证书 SHA-256：`9654a44c10e516f83fc6b1374e1a9d8ed3cbc2627d44761235467739ad4cb1a7`）。
- 使用 ARM64 原生 aapt2 自动构建。

## 未验证 / 限制
- **未在真机上实际操作无线调试配对、插件自更新或插件文档弹窗**；通知栏 RemoteInput、mDNS 自发现、
  系统弹窗生命周期、WebView 文档显示、复制到剪贴板和导出 `.txt` 均需真机验收。
- 必须在系统配对弹窗保持打开时提交配对码；关闭弹窗或超时后需重新打开获取新码。
- 本机 mDNS 可能探测不到自己的配对端口，此时需要用户在通知栏补填端口。
- 通知输入需要通知权限；部分国产 ROM 可能需要允许原生通知样式或悬浮通知权限。
  本版不再提供悬浮窗配对。
- 系统弹窗里配对端口的显示格式由系统决定；本版只提供手动输入兜底。
- 插件自更新需要插件在自身代码中调用 `dioxamine.plugin.*`（或提供 `updateJson`）；
  内置的天树刷机 v0.2.5 尚未接入该 API，需要在插件侧补充更新入口。
