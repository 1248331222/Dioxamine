# Dioxamine 增强版插件开发文档（v0.0.37 完整版）

适用版本：**Dioxamine 增强版 v0.0.37**

| 项目 | 值 |
| --- | --- |
| 包名 | `io.github.rhythmcache.dioxamine.enhanced` |
| versionName | `0.0.37` |
| versionCode | `10037` |
| 签名 | 固定 release（与官方版签名不同，不能互相覆盖） |
| 权限声明 | 分组仍为 `adb` / `common` / `fastboot`；`common: ["wireless"]` 自 v0.0.8 起可用 |

本文档覆盖插件结构、清单、权限、WebView 沙箱，以及完整的 Bridge API：
`adb`、`fastboot`、`fs`、`archive`、`http`、`tempFile`、UI/主题/语言/日志。
v0.0.8 起新增：**本机无线调试配对（v0.0.10 起仅通知栏输入）、自动探测配对与连接端口、
`dioxamine.adb.wireless` 插件 API、`common: ["wireless"]` 权限**。
v0.0.10 变更：**彻底移除悬浮窗配对方式，只保留通知栏配对**。不再声明
`SYSTEM_ALERT_WINDOW`，不再申请「显示在其他应用上层」，也不再读取开发者选项
「允许在“设置”上重叠显示」；`startSession()` 不再接受 `mode`，会话状态改用
`inputMethod: "notification"`。Android 设置页默认隐藏第三方悬浮窗，通知栏输入
在系统配对弹窗保持打开时更可靠。
v0.0.12 新增：**插件自更新 API `dioxamine.plugin.*`**（`getInfo`/`checkUpdate`/
`installUpdate`/`cancelUpdate`，支持 http/https/file/content/本机路径更新源，
安装前宿主确认）；v0.0.13 重新内置天树刷机 v0.2.5（versionCode 7），v0.0.16 后续更新内置包至 v0.2.8（versionCode 10）；v0.0.14 更新源切到本仓库 Releases，并启用 GitHub Actions 固定签名云构建；v0.0.15 插件页“插件文档”改为应用内弹窗，支持全文复制和导出纯文本；v0.0.16 优化 Fastboot 大文件刷写（USB 批量传输、长时间写入等待、raw 分片流水线与快速切片），并让 `--disable-verity`/`--disable-verification` 按 AOSP 规则只作用于 vbmeta（必要时 boot）且不再生成整份临时副本；v0.0.17 新增 OTA `payload.bin` 原生解析/提取与 `super.img` 打包；v0.0.18 新增原生 `archive.zipPack`，并将底部 tab 与用户可见的“插件”文案更名为“创意工坊”；v0.0.19 为 payloadExtract 与 zipPack 增加自动并行，并把 zipPack 默认 deflate level 调整为速度优先的 1；v0.0.20 修复 sparse super 校验读取超过 1MB 镜像时偏移错误的问题；v0.0.21 让 payloadExtract 在单个大分区内按 operation 并行提取；v0.0.22 移除插件顶部固定栏，支持返回软件时插件后台运行，并更新创意工坊说明文案；v0.0.23 修改返回键：第一次返回就弹出「后台运行 / 退出插件 / 取消」选择，取消后不计数并转发给插件；v0.0.26 修复后台插件页面残留和切 tab 后退出；v0.0.27 前台插件整屏不透明覆盖、取消三次强退回到第一次弹窗、支持多个插件后台运行。；v0.0.28 新增液态玻璃底栏（Kyant0 AndroidLiquidGlass）、蓝灰配色与底栏开关。；v0.0.29 将同款玻璃切换条用到工坊、ADB、Fastboot、scrcpy 页面，卡片统一为磨砂样式，插件以圆形展开方式进入和退出。；v0.0.30 新增按需调用的 `dioxamine.ui` 接口（卡片、按钮、标签栏、开关样式与主题颜色），内部页面卡片与对话框背景模糊同步适配。；v0.0.31 工坊新增「九头蛇工坊」插件仓库，仓库页可在原版仓库与九头蛇工坊之间切换；
v0.0.32 Fastboot 行为对齐 AOSP 并修复无线自配对通知栏输入；v0.0.33 接入 arm64 原生 liblzma（XZ 解压加速）、并行校验与 CI 提速；
v0.0.34 新增工坊已安装插件更新提示与底部角标、`archive.payloadToSuper`、ZIP 内压缩 payload 并行提取、`zipPack` 的 `auto` 压缩，并重新内置天树刷机 v0.4.3（versionCode 25）；v0.0.35 新增 DSH 本地 HTTP 桥与共享 `DioxOps` 执行层；v0.0.36 将 fastboot 协议与刷写策略进一步对齐 AOSP（响应分包/粘包重组、`getvar` INFO 解析、slot 动态解析、fastbootd 门控、刷写前分区检查、`-w` 擦除 `metadata`、移除 raw 流式采样捷径），并统一 UI/插件/DSH 的 fastboot 操作锁。v0.0.37 补齐 fastboot 与 AOSP 的剩余差距：`flashall`/`update <zip>`（`android-info.txt` 校验、AOSP images 表、主/副槽、`super_empty.img` 动态分区、`update-super` 与 resize、fastbootd 自动重连）、boot 镜像重打包（`flash:raw`、`boot KERNEL [RAMDISK [SECOND]]`、`bootFile` 的 `base/cmdline/dtb/ramdisk`，header v0-v4）、`format[:fs[:size]]`（调用 `mke2fs`/`make_f2fs`，缺失时报 `FORMAT_UNSUPPORTED`）、USB 读重试与端点 clear-halt、`flash` 无文件名复用已 stage 镜像、`boot` 无参数启动已 stage 镜像、`fetch` 必须给输出文件。

v0.0.7 的 Fastboot 参数化执行、vbmeta 改写、参数化 flashFile/bootFile、
设备连接管理、取消/暂存/读取、能力清单、结构化错误全部保留。

> 增强版与官方版包名、签名不同，可并存安装，但设置、设备记录、插件、权限互不迁移。
> 新 API 请做特性探测，不要只依赖 `versionCode`：
>
> ```javascript
> const hasExec = typeof dioxamine.fastboot.exec === "function";
> const hasFs = !!(dioxamine.fs && dioxamine.fs.roots);
> const caps = await dioxamine.getHostCapabilities();
> ```

---

## 目录

1. [版本与新增能力总览](#1-版本与新增能力总览)
2. [插件包结构](#2-插件包结构)
3. [plugin.json 清单](#3-pluginjson-清单)
4. [权限与授权](#4-权限与授权)
5. [运行环境与沙箱](#5-运行环境与沙箱)
6. [Bridge API 总览](#6-bridge-api-总览)
7. [存储 API：dioxamine.fs](#7-存储-apidioxaminefs)
8. [压缩包 API：dioxamine.archive](#8-压缩包-apidioxaminearchive)
9. [网络 API：dioxamine.http](#9-网络-apidioxaminehttp)
10. [Fastboot API](#10-fastboot-api)
11. [ADB API](#11-adb-api)
12. [临时文件：dioxamine.tempFile](#12-临时文件dioxaminetempfile)
13. [UI、主题、语言与日志](#13-ui主题语言与日志)
14. [错误处理与错误码](#14-错误处理与错误码)
15. [实战：脚本式线刷与线刷助手](#15-实战脚本式线刷与线刷助手)
16. [大文件与性能](#16-大文件与性能)
17. [安全与审核建议](#17-安全与审核建议)
18. [打包、安装与更新](#18-打包安装与更新)
19. [调试](#19-调试)
20. [已知限制与未验证项](#20-已知限制与未验证项)
21. [附录：最小可用插件模板](#附录最小可用插件模板)

---

## 1. 版本与新增能力总览

### 1.1 与官方版的差异

| 项目 | 官方版 | 增强版 v0.0.36 |
| --- | --- | --- |
| 包名 | `io.github.rhythmcache.dioxamine` | `io.github.rhythmcache.dioxamine.enhanced` |
| versionName | 0.0.6 | 0.0.36 |
| versionCode | 10006 | 10036 |
| 签名 | release | release（不同 keystore） |
| 插件数据 | 独立 | 独立，不迁移 |

### 1.2 增强能力

| 能力 | 权限 | 主要 API | 额外条件 |
| --- | --- | --- | --- |
| 真实文件系统读写 | `storage` | `dioxamine.fs.*` | 共享存储需系统「所有文件访问」 |
| 压缩包解压 / 线刷包识别 | `archive` | `dioxamine.archive.*` | 读写共享存储需系统授权 |
| OTA payload 解析/提取与 super 打包 | `archive` | `archive.payloadInspect`、`payloadExtract`、`superPack`、`cancel` | 共享存储需系统授权；payload 仅完整 v2；super 仅 slot `a` |
| ZIP 打包 | `archive` | `archive.zipPack` | 源目录必须存在；共享存储需系统授权；默认自动并行，最多 4 线程 |
| 流式下载 / 二进制响应 | `network` | `http.download()`、`fetch({responseType})` | 写共享存储还需 `storage` |
| 参数化 Fastboot CLI 执行 | `fastboot` | `fastboot.exec()` | 需 Fastboot 设备 |
| 参数化刷写 / vbmeta 改写 | `fastboot`（+ `storage`） | `flashFile(..., options)`、`--disable-verity` 等 | 沙盒外路径需存储授权 |
| 设备连接管理 | Fastboot：`fastboot`；ADB：`shell` | `listDevices` / `selectDevice` / `connectTcp` / `disconnect` / `waitForDevice` | 运行页需绑定对应 ViewModel |
| 本机无线调试配对与控制 | `common: ["wireless"]` | `dioxamine.adb.wireless.*`（仅通知栏输入、端口探测、配对、连接、断开） | Android 11+；通知权限；运行页需绑定 ViewModel |
| 取消 / 暂存 / 读取 | `fastboot` | `cancel`、`stageFile`、`fetch` | — |
| 宿主能力查询 | 无 | `getHostCapabilities()` | — |
| 结构化错误 | 无 | 新 API 的 `Error.code` | — |

旧 API 的签名与行为保持不变。

---

## 2. 插件包结构

插件是一个 ZIP 包，`plugin.json` 必须位于压缩包**根目录**：

```
com.example.myplugin.zip
├── plugin.json         必需
├── index.html          必需（entry 指向它）
├── app.js
├── styles.css
└── icon.png            可选，建议 512×512
```

安装包限制：

- 解压后总大小 ≤ **500 MB**；
- 条目数 ≤ **5000**；
- 只引用包内相对路径，禁止 `..` 和开头 `/`。

HTML 只能引用包内资源：

```html
<link rel="stylesheet" href="styles.css">
<script src="app.js"></script>
<img src="icon.png">
```

插件 WebView 会拦截外部资源加载、`window.fetch()` 和 `XMLHttpRequest`；
远程脚本、图片、样式一律不可用，联网必须走 `dioxamine.http.*`。

---

## 3. plugin.json 清单

```json
{
  "schemaVersion": 1,
  "id": "com.example.flashscript",
  "name": "Fastboot 脚本执行器",
  "description": "执行参数化 fastboot 命令",
  "version": "1.0.0",
  "versionCode": 1,
  "author": "Your Name",
  "entry": "index.html",
  "icon": "icon.png",
  "minAppVersionCode": 10031,
  "permissions": {
    "adb": ["shell"],
    "common": ["storage", "archive", "network"],
    "fastboot": ["fastboot"]
  },
  "fullscreen": false,
  "interceptBackButton": false,
  "interceptVolumeButtons": false,
  "homepage": "https://example.com",
  "updateJson": "https://example.com/update.json"
}
```

| 字段 | 类型 | 必需 | 说明 |
| --- | --- | --- | --- |
| `schemaVersion` | int | 是 | 固定 `1` |
| `id` | string | 是 | 反向域名，小写；正则 `^[a-z0-9]+(\.[a-z0-9_]+)+$` |
| `name` | string | 是 | 显示名称，最多 **100** 字符 |
| `description` | string | 否 | 最多 **1000** 字符 |
| `version` | string | 是 | 语义版本字符串 |
| `versionCode` | int | 是 | 递增整数，`>= 1` |
| `author` | string | 否 | 最多 **100** 字符 |
| `entry` | string | 是 | 入口 HTML，相对路径，禁止 `..` 和开头 `/` |
| `icon` | string | 否 | 图标相对路径，规则同 `entry` |
| `minAppVersionCode` | int | 否 | 最低 App versionCode，不满足会拒绝安装 |
| `permissions` | object | 否 | 只允许 `adb` / `common` / `fastboot` 三个子键 |
| `fullscreen` | bool | 否 | 隐藏顶栏 |
| `interceptBackButton` | bool | 否 | 拦截返回键并转发 JS |
| `interceptVolumeButtons` | bool | 否 | 拦截音量键并转发 JS |
| `homepage` | string | 否 | 项目主页 |
| `updateJson` | string | 否 | 更新检查 JSON，必须 http/https |

### 3.1 权限取值

| 分组 | 允许值（含别名） |
| --- | --- |
| `adb` | `shell`、`push`、`pull`、`install`、`forward`、`reverse` |
| `common` | `network`（`internet`）、`storage`（`files`、`all_files`、`storage.full`）、`archive`（`extract`、`unzip`）、`wireless`（`adb.wireless`、`wifi_debugging`、`pairing`） |
| `fastboot` | `fastboot` |

权限放错分组或拼写错误会在安装时报错并给出提示。
`plugin.json` 的权限分组仍为 `adb` / `common` / `fastboot`。使用本机无线调试 API 时需要新增 `common: ["wireless"]`；不使用该 API 的插件无需改动。Fastboot 连接管理仍沿用 `fastboot`，原有 ADB 连接管理仍沿用 `shell`。

---

## 4. 权限与授权

### 4.1 两层权限

1. **插件权限**（清单声明 + 用户弹窗）
   - `storage`：`dioxamine.fs.*`
   - `archive`：`dioxamine.archive.*`
   - `network`：`http.fetch` / `http.download` / `dioxamine.plugin.*` 自更新
   - `fastboot`：所有 `fastboot.*`
   - `shell`：ADB shell、交互 shell、原有 ADB 连接管理
   - `wireless`：本机无线调试配对、端口探测、连接/断开、权限请求（`dioxamine.adb.wireless.*`）
   - 用户可选「仅本次允许」「始终允许」「拒绝」，可在设置 → 插件权限里撤销。
2. **系统权限**
   - Android 11+：`MANAGE_EXTERNAL_STORAGE`（所有文件访问）
   - Android 7–10：`WRITE_EXTERNAL_STORAGE`

即使声明了 `storage`，系统「所有文件访问」未开启时，`fs` 也只可访问
App 沙盒（私有目录、缓存、应用专属外部目录）。

### 4.2 请求系统存储授权

```javascript
const roots = await dioxamine.fs.roots();
console.log(roots.allFilesAccess); // 系统级授权是否已开启

if (!roots.allFilesAccess) {
    await dioxamine.fs.requestAccess(); // 打开系统授权页
}
```

`requestAccess()` 在 Android 11+ 打开「所有文件访问」页面，旧版本打开应用详情页；
用户打开开关返回后，重新调用 `roots()` 确认。

### 4.3 授权建议

- 在用户点击「选择文件」「导出」「解压」「下载到 Download」时再请求权限。
- 删除、覆盖、刷写前使用 `showDialog` 二次确认。
- 刷机类操作先展示 `dryRun` 的步骤列表，再让用户确认。

---

## 5. 运行环境与沙箱

- 独立 WebView，资源通过
  `https://appassets.androidplatform.net/plugin/...` 加载。
- `allowFileAccess` / `allowContentAccess` 为 `false`；除本地插件资源外的请求被拦截。
- Bridge 就绪后执行插件逻辑：

```javascript
function init() {
    // ...
}

if (window.dioxamine && window.__dioxamine_bridge_ready) {
    init();
} else {
    window.addEventListener("dioxamine-bridge-ready", init, { once: true });
}
```

- `console.log/warn/error/info/debug` 转发到 Logcat，标签如 `Plugin:<插件ID>/Console`。
- 主题变化：`dioxamine.onThemeChange(fn)`；语言变化：`dioxamine.onLanguageChange(fn)`。

### 5.1 CSS 主题变量

```css
body {
    background: var(--dioxamine-bg, #121212);
    color: var(--dioxamine-fg, #ffffff);
}
.card {
    background: var(--dioxamine-card-bg, #1e1e1e);
    border: 1px solid var(--dioxamine-outline-variant, #333);
}
.muted {
    color: var(--dioxamine-on-surface-variant, #9aa3b2);
}
```

---

## 6. Bridge API 总览

| 命名空间 | 作用 | 关键方法 |
| --- | --- | --- |
| `dioxamine.adb` | 已连接 ADB 设备 | `getActiveDevice`、`shellExec`、`openInteractiveShell`、`pull`、`push`、`forward*`、`reverse*`、`listDevices`、`selectDevice`、`connectTcp`、`disconnect`、`waitForDevice` |
| `dioxamine.adb.wireless` | 本机无线调试 | `status`、`discoverPorts`、`discoverPairing`、`startSession`、`submitCode`、`submitPort`、`getSession`、`waitSession`、`cancelSession`、`pair`、`connect`、`disconnect`、`openSettings`、`requestPermissions` |
| `dioxamine.fastboot` | Fastboot 设备 | `getActiveDevice`、`getVariable`、`rawCommand`、`flash`、`flashFile`、`boot`、`bootFile`、`exec`、`erase`、`reboot`、`stage*`、`fetch`、`cancel`、`listDevices`、`selectDevice`、`connectTcp`、`disconnect`、`waitForDevice` |
| `dioxamine.fs` | 宿主文件系统 | `roots`、`requestAccess`、`list`、`readFile`、`writeFile`、`copy`、`delete`、`importUri`、`exportUri` |
| `dioxamine.archive` | 压缩包 / 线刷包 / OTA payload / super | `detect`、`list`、`extract`、`inspect`、`payloadInspect`、`payloadExtract`、`superPack`、`cancel`、`zipPack` |
| `dioxamine.http` | HTTP 客户端 | `fetch`、`download` |
| `dioxamine.plugin` | 插件自更新 | `getInfo`、`checkUpdate`、`installUpdate`、`cancelUpdate` |
| `dioxamine.tempFile` | 会话级临时文件 | `create()` → `write/read/seek/delete` |
| `dioxamine.*` | UI / 能力 / 主题 / 语言 / 日志 | `getHostCapabilities`、`showToast`、`showDialog`、`openBrowser`、`getTheme`、`buttons`、`haptics` |

约定：除同步 UI 方法外，均返回 `Promise`；失败 reject `Error`。新 API 的
`Error` 带 `code`（见第 14 节）。

---

## 7. 存储 API：dioxamine.fs

**权限**：`common: ["storage"]`
**系统条件**：访问 App 沙盒外路径需「所有文件访问」

### 7.1 路径规则

- 必须是**绝对路径**，如 `/sdcard/Download/rom.zip`。
- 允许根：
  - App 沙盒：`filesDir`、`cacheDir`、`noBackupFilesDir`、应用外部目录；
  - 共享存储：`/sdcard`、`/storage/**`、`/mnt/media_rw/**`（需系统授权）。
- 路径先 canonical 化再校验；`..`、符号链接无法逃逸。
- 其他 App 私有目录 `/data/data/...` 不可访问。

### 7.2 方法表

| 方法 | 说明 | 返回 |
| --- | --- | --- |
| `roots()` | 列出存储根与权限状态 | `{ allFilesAccess, storageDeclared, roots: [{path,label,kind,readable,writable}] }` |
| `requestAccess()` | 打开系统授权页 | `{ granted, openedSettings }` |
| `stat(path)` | 查看文件/目录 | `{ exists, entry }` |
| `exists(path)` | 是否存在 | `boolean` |
| `list(path)` | 列目录，目录在前，最多 5000 项 | `{ path, count, entries }` |
| `readText(path, maxBytes)` | 读 UTF-8，默认 1 MB，上限 4 MB | `{ text, size, truncated }` |
| `writeText(path, text, {append})` | 写/追加文本 | `{ path, size }` |
| `readFile(path, {chunkSize})` | 读为 `Uint8Array`，按 4 MB 分块 | `Uint8Array` |
| `writeFile(path, data, {append})` | 写 `Uint8Array`/`ArrayBuffer`/字符串 | `{ path, bytesWritten, size }` |
| `mkdirs(path)` | 创建目录 | `{ path, created, isDirectory }` |
| `delete(path, recursive)` | 删除文件/目录 | `{ deleted, path }` |
| `rename(src, dst)` | 同文件系统重命名/移动 | `{ renamed, path }` |
| `copy(src, dst, {overwrite})` | 复制文件 | `{ path, bytes }` |
| `importUri(requestId, destPath)` | SAF 选择结果复制到真实路径 | `{ path, bytes }` |
| `exportUri(sourcePath, requestId)` | 真实文件复制到 SAF 目标 | `{ bytes, name }` |

`entry` 字段：`name`、`path`、`isDirectory`、`isFile`、`size`、`lastModified`、
`readable`、`writable`。

### 7.3 示例

```javascript
const listing = await dioxamine.fs.list("/sdcard/Download");
listing.entries.forEach(e => console.log(e.isDirectory ? "[D]" : e.size, e.name));

await dioxamine.fs.writeText("/sdcard/Download/plugin.log", "step 1\n", { append: true });

const bytes = await dioxamine.fs.readFile("/sdcard/Download/boot.img");
await dioxamine.fs.writeFile("/sdcard/Download/boot-copy.img", bytes);

await dioxamine.fs.copy("/sdcard/Download/a.zip", "/sdcard/Download/b.zip", { overwrite: true });
await dioxamine.fs.rename("/sdcard/Download/b.zip", "/sdcard/Download/c.zip");
await dioxamine.fs.delete("/sdcard/Download/tmp", true);
```

### 7.4 SAF 导入导出

```javascript
// 导入
const picked = await dioxamine.requestFilePicker("open");
const imported = await dioxamine.fs.importUri(
    picked.requestId,
    "/sdcard/Download/imported.bin"
);

// 导出
const target = await dioxamine.requestFilePicker("create");
await dioxamine.fs.exportUri(imported.path, target.requestId);
```

`requestId` 一次性使用，过期或重复使用报 `Invalid or expired safRequestId`。

---

## 8. 压缩包 API：dioxamine.archive

**权限**：`common: ["archive"]`
**系统条件**：读写共享存储需系统授权

### 8.1 支持格式

| 格式 | 识别 | 典型来源 |
| --- | --- | --- |
| ZIP | `PK\x03\x04` | 小米 fastboot、OTA、通用 zip |
| TAR | `ustar`/校验和 | 通用 |
| TAR.GZ / TGZ | GZIP + TAR | Google 工厂镜像 |
| TAR.MD5 | 文件名 | 三星 Odin 包 |
| GZIP（单文件） | `1f 8b` | `super.img.gz` |

不支持：7z、RAR、加密 ZIP；通用 `archive.extract` 不支持 XZ（payload 内部的
`REPLACE_XZ` 由 8.5 的专用接口支持）。

### 8.2 方法表

| 方法 | 说明 | 返回 |
| --- | --- | --- |
| `detect(path)` | 识别格式 | `{ format, label, supported }` |
| `list(path)` | 索引条目，最多 20000 项 | `{ format, path, count, entries:[{name,size,isDirectory}] }` |
| `extract(path, dest, options)` | 解压 | `{ format, destDir, files, directories, skipped, bytes }` |
| `inspect(path)` | 线刷包识别 | `{ format, packageType, device, images, scripts, nestedArchives, warnings }` |
| `payloadInspect(path, options?)` | 解析 OTA payload | `{ source, payloadPath, version, payloadCompression, payloadStored, isFull, blockSize, partitions, warnings }` |
| `payloadExtract(path, dest, options?)` | 提取 payload 分区 | `{ taskId, destDir, files, bytes, partitions, skipped, threads, warnings }` |
| `payloadToSuper(options)` | 从 payload 直接生成 super.img（逻辑分区不落地中间镜像） | `{ taskId, path, size, rawSize, sparse, chunks, totalBlocks, sha256, physical, partitions, skipped, warnings, threads }` |
| `superPack(options)` | 打包 super.img | `{ taskId, path, size, rawSize, sparse, chunks, totalBlocks, sha256, partitions, warnings }` |
| `zipPack(sourceDir, dest, options?)` | 原生 ZIP 打包 | `{ taskId, path, size, entries, bytes, compression, level, warnings }` |
| `cancel(taskId?)` | 取消 payload/super 任务 | `{ cancelled }` |

`extract` 选项：

```javascript
{
  entries: ["images/boot.img"], // 可选，精确匹配条目名
  overwrite: true,              // 默认 true
  onProgress: p => {}            // { filesDone, bytesOut, currentEntry }
}
```

`inspect` 的镜像项：`{ entry, partition, size }`。
包型：`google_factory`、`xiaomi_fastboot`、`mtk_scatter`、
`qualcomm_rawprogram`、`odin_tar`、`generic`。

### 8.3 示例

```javascript
const info = await dioxamine.archive.inspect("/sdcard/Download/rom.tgz");
console.log(info.packageType, info.device, info.images.length);

const stats = await dioxamine.archive.extract(
    "/sdcard/Download/rom.tgz",
    "/sdcard/Download/rom",
    {
        overwrite: true,
        onProgress: p => console.log(p.filesDone, p.currentEntry)
    }
);
```

### 8.4 安全规则

- 条目名规范化，canonical 路径必须位于目标目录内，ZIP-slip 被阻止。
- TAR 符号链接/硬链接跳过，不创建。
- 损坏或截断的包抛错；不要自动继续刷写。

### 8.5 OTA `payload.bin`：`payloadInspect` / `payloadExtract`

`dioxamine.archive.payloadInspect(path, options?)` 和
`dioxamine.archive.payloadExtract(path, destPath, options?)` 原生解析 OTA 的
`payload.bin`，不依赖外部 `payload-dumper`。`path` 可以是直接存放的
`payload.bin`，也可以是 ZIP；ZIP 只识别根目录的 `payload.bin`，不会整包解压。

只支持 **major version 2 的完整 OTA**：`minor_version == 0`、没有
`partial_update`、操作类型均在支持范围内。增量、`SOURCE_*` 等不支持的
payload 会在 `payloadInspect` 返回 `isFull: false`，提取时抛
`UNSUPPORTED_PAYLOAD`。

支持的操作：`REPLACE`（无压缩）、`REPLACE_BZ`（bzip2）、`REPLACE_XZ`（XZ）、
`ZSTD`、`ZERO`、`DISCARD`。一个 operation 可以覆盖多个 `dst_extents`；数据按
extent 顺序流式解压并写入对应位置。`data_sha256_hash` 校验压缩数据块，
`new_partition_info.hash` 校验完整分区；`verify: false` 会跳过这两类比对
（仍会计算用于结果返回的 SHA-256），但会降低可靠性。

`payloadInspect` 返回：

```javascript
{
  source: "/sdcard/Download/ota.zip",
  payloadPath: "/sdcard/Download/ota.zip!/payload.bin",
  version: 2,
  payloadCompression: "stored",   // stored / deflated / other；直接 payload.bin 为 stored
  payloadStored: true,            // true 表示可随机访问并行
  isFull: true,
  blockSize: 4096,
  partitions: [
    {
      name: "boot",
      size: 67108864,
      sha256: "…",       // manifest 提供时存在
      operations: 32,
      compression: ["xz", "bzip2"]
    }
  ],
  warnings: []
}
```

`payloadExtract` 返回：

```javascript
{
  taskId: "archive-…",
  destDir: "/sdcard/Download/ota-out",
  files: 2,
  bytes: 100663296,
  partitions: [
    { name: "boot", path: "/sdcard/Download/ota-out/boot.img", size: 67108864, sha256: "…" }
  ],
  skipped: [],
  threads: 4,                      // 实际使用线程数
  warnings: []
}
```

`payloadExtract` 选项：

```javascript
{
  partitions: ["boot", "vendor_boot"], // 省略或空数组表示全部
  overwrite: true,                     // 默认 true；false 时已存在的输出记入 skipped
  verify: true,                        // 默认 true
  threads: 0,                          // 默认 0=自动，最多 4；按 operation 并行
  taskId: "extract-boot",              // 可选；不传由宿主生成
  onProgress: p => {}                  // 任务进度，见 8.7
}
```

输出文件为 `<destPath>/<分区名>.img`；目标目录不存在时会创建。写入先落到
`.part` 临时文件，全部成功后才重命名为最终文件；失败或取消会清理临时文件。
`partitions` 里出现不存在的分区名时抛 `INVALID_ARGUMENT`。

v0.0.21 起并发单位为 operation：单个大分区内的多个 operation 也会在最多 4 个线程
间并行。`threads` 为 0 时自动选择（不超过 4），为 1–4 时作为上限；结果中的
`threads` 是实际使用的线程数。直接 `payload.bin`、ZIP 内 STORED payload 以及
v0.0.34 起的压缩 ZIP entry 都支持并行：压缩 entry 会先流式解压到宿主私有临时
目录（`cacheDir/archive_tmp`，进度阶段 `preparingPayload`），再复用随机访问并行
提取器，任务结束（成功/失败/取消）后删除临时文件；空间不足报 `IO_ERROR`。单个
operation 的压缩流无法拆分，最终整分区 SHA-256 并行校验（最多 4 分区同时）。

### 8.6 `super.img` 打包：`superPack`

`dioxamine.archive.superPack(options)` 把逻辑镜像按顺序打包成 Android
dynamic partition 的 `super.img`。默认参数针对 pad4.04/turner：
`superSize = 0x2C0000000`（11,811,160,064）、metadata 65536 字节 × 3 组、
logical block 4096、header version 10.2。只支持 slot `a`；会自动生成
`<name>_a` 与空的 `<name>_b` 分区定义，组为 `default` / `main_a` / `main_b`。

```javascript
const result = await dioxamine.archive.superPack({
  outputPath: "/sdcard/Download/super.img",
  superSize: 0x2C0000000,
  slot: "a",
  groupMaxA: 0x2C0000000,
  groupMaxB: 0x2C0000000,
  metadataMaxSize: 65536,       // 默认 65536
  metadataSlotCount: 3,         // 默认 3
  logicalBlockSize: 4096,       // 仅支持 4096
  headerVersion: "10.2",        // 仅支持 10.2
  virtualAb: true,              // 默认 true，写入 VIRTUAL_AB flag
  sparse: true,                 // 默认 true；false 输出 superSize 字节 raw
  verify: true,                 // 默认 true
  overwrite: true,              // 默认 true
  images: [
    { partition: "system", path: "/sdcard/Download/system.img" },
    { partition: "vendor", path: "/sdcard/Download/vendor.img" }
  ],
  taskId: "pack-super",         // 可选
  onProgress: p => {}           // 任务进度，见 8.7
});
```

`superSize`、`groupMaxA`、`groupMaxB`、`images` 必填；`groupMax*` 为 0
表示不限制。`images` 的顺序就是分区布局顺序；每个分区数据按 1 MiB 对齐，
首个分区从 metadata 之后的 1 MiB 对齐位置开始。分区名不能以 `_a`/`_b`
结尾。源镜像大小必须是正数且为 512 字节倍数；若不是 4096 字节倍数，
sparse RAW chunk 会向上补零到 4K，extent 仍保留精确的 512 字节 sector 数。

打包器生成：

- 两个 geometry 副本、6 份完全一致的 metadata（3 个主槽 + 3 个备份槽）；
- metadata header / tables 的 SHA-256 checksum，以及 geometry checksum；
- 20 个分区定义（10 个逻辑镜像时）、extent、3 个组和 1 个 block device；
- sparse 输出（Android sparse，4096 block）或 raw 输出；
- 源镜像末尾 64 字节不是 `AVBf` 时在 `warnings` 中提示（不阻止打包）。

`superPack` 返回：

```javascript
{
  taskId: "archive-…",
  path: "/sdcard/Download/super.img",
  size: 2085156,                  // 输出文件实际大小
  rawSize: 11811160064,           // superSize
  sparse: true,
  chunks: 22,
  totalBlocks: 2883584,
  sha256: "…",                    // 输出文件 SHA-256
  partitions: [
    {
      name: "system_a",
      slot: "a",
      startSector: 2048,
      sectors: 1048576,
      bytes: 536870912,
      source: "/sdcard/Download/system.img"
    }
  ],
  warnings: []
}
```

`verify: true` 会回读输出与源镜像逐字节比对，并校验 metadata/sparse 结构；
`verify: false` 跳过数据回读，但仍校验 metadata 与 sparse 结构。输出已存在且
`overwrite: false` 时抛 `OUTPUT_EXISTS`。

v0.0.20 修复了 sparse 输出校验时 `SparseRawAccess.readRaw` 缺少 chunk 内块偏移的问题：
镜像超过 1 MiB 后回读会重复读 chunk 开头，导致 `verify: true` 误报
`INVALID_SUPER: Data mismatch for <partition>_a`。现在按 chunk 内块偏移定位并修正
可用长度；新增大于 1 MiB 的 `verify: true` 回归测试。源镜像不会被删除；输出路径不能与
任一输入镜像相同。写入使用输出目录下的 `.part` 临时文件，成功后重命名，
失败或取消会清理。

### 8.7 长任务进度与取消

`payloadExtract` 和 `superPack` 的 `onProgress` 会收到：

```javascript
{
  taskId: "archive-…",
  phase: "extracting",  // checking / preparingPayload / extracting / packing / verifying / done / cancelled
  partition: "boot",
  current: 1048576,
  total: 67108864,
  percent: 1,
  message: "Extracting boot"
}
```

宿主通过
`window.__dioxamine_archive_task_progress(callbackId, payloadJsonString)`
投递进度；这是 v0.0.17 新增的独立回调，旧的
`__dioxamine_archive_progress` 和 `archive.extract` 进度格式不变。进度约每
200ms 节流一次，`done`/`cancelled` 和首次 `checking` 会强制上报。

`await dioxamine.archive.cancel(taskId?)`：

- 传 `taskId`：取消对应活跃任务；
- 不传或传空字符串：取消当前插件所有活跃的 payload/super 任务；
- 返回 `{ cancelled: true|false }`。

取消是协作式的，任务会在下一个数据块边界停止，清理 `.part` 文件并 reject
`CANCELLED`；不会留下最终输出文件。`taskId` 可由调用方指定，未指定时宿主
生成并随 `payloadExtract`/`superPack` 结果返回；同一个活跃 `taskId` 不能重复
使用，否则抛 `INVALID_ARGUMENT`。

### 8.8 payload / super 错误码

除第 14 节通用错误码外，新增：

| code | 含义 |
| --- | --- |
| `INVALID_PAYLOAD` | payload 头、manifest、operation 或数据范围无效/截断 |
| `UNSUPPORTED_PAYLOAD` | 非完整 OTA v2，或包含不支持的增量/操作类型 |
| `HASH_MISMATCH` | 压缩数据块或完整分区 SHA-256 不匹配 |
| `INVALID_SUPER` | superSize、group、metadata、镜像大小或对齐参数不合法 |
| `OUTPUT_EXISTS` | 输出已存在且 `overwrite: false` |

### 8.9 原生 ZIP 打包：`zipPack`

`dioxamine.archive.zipPack(sourceDir, destPath, options?)` 由宿主原生流式
打包 ZIP，不经过 JS，也不依赖外部 `zip` 命令。

```javascript
const result = await dioxamine.archive.zipPack(
    "/sdcard/Download/rom",
    "/sdcard/Download/rom.zip",
    {
        entries: ["boot.img", "images/"], // 可选；省略或空数组=递归全部
        compression: "deflate",           // "deflate" | "store" | "auto"；默认 deflate
        level: 1,                         // 默认 1（速度优先）；1–9；仅 deflate 有效
        threads: 0,                       // 默认 0=自动，最多 4 线程
        overwrite: true,                  // 默认 true
        taskId: "pack-rom",               // 可选
        onProgress: p => {}               // 任务进度
    }
);
```

返回：

```javascript
{
  taskId: "archive-…",
  path: "/sdcard/Download/rom.zip",
  size: 123456789,
  entries: 42,
  bytes: 234567890,
  compression: "deflate",
  level: 1,
  storedEntries: 0,
  deflatedEntries: 42,
  warnings: []
}
```

- 只使用标准 ZIP `store` / `deflate`，不使用 zstd；默认 level 1（速度优先）。
- `compression: "auto"`（v0.0.34）：按文件扩展名判断，`.img`/`.raw`/`.zip`/`.apk`/`.gz`/`.xz`/`.zst`/`.bz2`/`.7z`/`.rar`/`.jpg`/`.jpeg`/`.png`/`.webp`/`.mp4`/`.so`/`.dex`/`.odex`/`.vdex`/`.apex` 用 store，其余用 deflate；结果返回 `storedEntries`/`deflatedEntries`。
- 多文件 deflate 自动按文件并行，默认最多 4 线程；`threads: 1` 可强制顺序压缩。
- 输出中返回实际 `threads`；`store` 不做压缩，始终单线程。
- 自动支持 ZIP64；文件名使用 UTF-8，保留修改时间。
- 递归子目录，包含空文件和空目录；符号链接跳过并记入 `warnings`。
- 入口必须是 `sourceDir` 内的相对路径；拒绝绝对路径、`..` 和越界路径。
  输出路径不能位于源目录内。
- 输出先写入同目录 `.part` 临时文件，成功后重命名；失败或取消会清理。
- 不修改、不删除源目录和源文件。
- 复用现有 `archive` 权限；共享存储路径仍需 `storage` 权限。

新增进度字段：`entry`（当前相对路径）、`entriesDone`、`entriesTotal`，
仍通过 `onProgress` / `window.__dioxamine_archive_task_progress` 投递：

```javascript
{
  taskId, phase,       // checking / packing / done / cancelled
  entry: "images/system.img",
  entriesDone: 12,
  entriesTotal: 42,
  current: 1048576,
  total: 234567890,
  percent: 0,
  message: "Packing images/system.img"
}
```

取消使用现有 `dioxamine.archive.cancel(taskId?)`；不传或传空字符串取消当前
插件所有活跃 archive 任务。`zipPack` 与 `payloadExtract`、`superPack` 共用一个
`taskId` 命名空间，同一个活跃 `taskId` 不能重复使用。

`zipPack` 错误码：`INVALID_ARGUMENT`、`FILE_NOT_FOUND`、`OUTPUT_EXISTS`、
`PERMISSION_DENIED`、`IO_ERROR`、`CANCELLED`。

### 8.10 v0.0.19 的性能优化

- `payloadExtract`：默认自动并行解压（最多 4 线程）。v0.0.19 按分区并行；
  v0.0.21 进一步按 operation 并行，单个大分区内的多个 operation 也能用满线程
  （只有一个 operation 时仍为 1）。`threads` 可选 `0`（自动）或 `1`–`4`；结果为
  `threads` 实际使用值。直接读取 `payload.bin` 或 ZIP 中 STORED 的 `payload.bin`
  时启用并行；压缩 ZIP entry 自动回退顺序解压。分区选择、哈希校验、进度、取消和
  `.part` 清理语义不变。
- `zipPack`：多文件 `deflate` 默认自动并行压缩（最多 4 线程），按文件写入临时
  压缩数据后按原顺序组装标准 ZIP，支持 ZIP64/UTF-8/CRC；`store` 和单文件仍走
  顺序路径。默认 `level` 从 6 改为 1，速度优先；需要更小体积显式传 `level: 6` 等。
- 两个接口的 `threads: 0` 表示自动；非法值（负数或大于 4）抛 `INVALID_ARGUMENT`。
  结果增加 `threads` 字段；`getHostCapabilities().archive` 声明 `zipThreads`、
  `payloadThreads` 和 `zipDefaultLevel: 1`。


### 8.11 v0.0.21 的 payload 大分区并行

- 并发调度单位从分区改为 operation：同一分区内互不重叠的 operation 最多 4 个并行。
- 直接 `payload.bin` / ZIP STORED 使用共享 `FileChannel` 的位置读取与位置写入；
  多个 operation 可同时写同一 `.part` 临时分区的不同 extent。
- operation 按输出大小从大到小优先提交，减少最后一个大 operation 拖尾。
- `threads` 返回实际并发上限：单分区有多个 operation 时可大于 1，只有一个
  operation 或压缩 ZIP entry 回退时为 1。非法值仍抛 `INVALID_ARGUMENT`。
- 限制：单个 operation 内部的压缩流不能拆分；最终整分区 SHA-256 仍逐分区串行
  计算。若尾部主要卡在 `verifying`，需要后续版本再做校验流水线。
- 输出到 `/sdcard` 等共享存储时仍受 FUSE 与存储带宽限制，实际速度可能低于 CPU
  并行上限。

### 8.12 v0.0.20 的 super 校验修复

- 修复 `SparseRawAccess.readRaw` 在 chunk 内非起始块读取时缺少
  `(block - chunk.rawStartBlock) * 4096` 偏移的问题；同时修正跨 chunk 的可用长度。
- `superPack` 的 `verify: true` 现在可正确校验大于 1 MiB 的分区镜像，不再误报
  `INVALID_SUPER: Data mismatch for <partition>_a`。
- 新增回归测试：1 MiB + 512 字节镜像在 `verify: true` 下打包并逐字节回读校验。
- 插件侧无需修改参数；`verify: false` 仍可用于临时绕过，但宿主修复后建议保持
  `verify: true`。宿主错误对象包含 `code` 与详细 `message`，插件日志应展示
  `err.message`，避免把 `INVALID_SUPER` 统一翻译成“super 参数无效”。

### 8.14 v0.0.22 创意工坊与插件页界面调整

- **本机无线调试配对**：点击“开始本机配对”后，“打开开发者选项”按钮保持显示，随时可回到
  系统配对码弹窗；对话框内的配对不再依赖通知服务常驻，状态直接在对话框展示，因此不会因
  开发者选项在前台而错过配对窗口。
- **插件页顶部固定栏移除**：插件全屏显示插件内容，不再显示插件名、版本与返回按钮；状态栏
  与手势导航条保留安全内边距。退出路径改为：插件内 `exitPlugin()`、系统返回键、工坊后台列表。
- **插件后台运行（v0.0.26 修复）**：插件 WebView 宿主已从工坊 tab 分支移到 `MainActivity`
  根部（`when (selectedTab)` 之外）；选择“后台运行”后切到 ADB/Scrcpy/Fastboot/设置页，
  WebView 不再被销毁或重建。后台时容器零尺寸、原生 WebView 设为 `INVISIBLE` 并清除焦点，
  页面不再残留，普通界面保持可操作；只有前台插件才全屏覆盖。工坊顶部显示后台入口，可继续
  或退出；同一时间只运行一个插件。
- **返回键**：第一次按返回弹「离开插件」选择框；取消后不重置计数并转发返回事件；第二次
  提示“再按一次返回键强制退出”；第三次强制退出。
- **工坊页标题移除**：不再单独占用一行显示“创意工坊”，页面顶部直接是“已安装 / 浏览”切换栏。
- **说明文案**：中文改为“创意无限，想打造自己的工具，请参阅创意工坊文档”，其余 7 种语言同步。

### 8.15 v0.0.26 插件后台运行修复

- 拆分 `PluginsScreen`（工坊列表，留在工坊 tab）与 `PluginHost`（运行中的 WebView，放在
  `MainActivity` 根部），因此切 tab 不再销毁插件，也不会在默认 ADB 页叠加工坊列表。
- 后台插件零尺寸，原生 WebView 显式 `View.INVISIBLE`、清除焦点、不安装返回键处理，不会
  残留画面或阻挡触摸；选择“继续”时恢复原实例，不重新加载。
- 恢复三次返回：第一次弹窗、第二次提示、第三次强制退出；弹窗打开时返回只关闭弹窗。
- 单插件后台保留；同一时间一个前台插件。

### 8.16 v0.0.27 整屏覆盖、单弹窗返回与多后台

- **整屏覆盖**：前台插件以不透明 surface 铺满整个窗口（不再加状态栏/导航栏内边距），
  底层 tab 内容完全被遮住且不可点击；`manifest.fullscreen` / `setFullScreen(true)` 会
  进一步隐藏系统栏。
- **返回键**：取消“连按三次强制退出”。第一次返回即弹「后台运行 / 退出插件 / 取消」；
  取消后转发返回事件；彻底退出只走弹窗或 `exitPlugin()`。
- **多后台**：`PluginHostState.livePlugins` 按 ID 管理多个存活实例；打开新插件时旧前台
  自动转后台；工坊顶部列出所有后台插件，可逐个继续/退出；卸载只清理对应实例；后台 ≥3
  个时提示电量/内存占用。

### 8.17 v0.0.28 液态玻璃底栏与蓝灰配色

- **底栏**：使用开源库 [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)
  （Apache-2.0，`io.github.kyant0:backdrop` 2.0.0）实现的悬浮液态玻璃底栏。页面内容作为背景被
  底栏实时采样并模糊，图标和文字保持清晰。
- **手势**：按下即液滴跟随手指；松手时才切换页面。没有滑动的按下（点击或长按）切换到手指
  所在的标签；拖动时液滴跟手，松手吸附到最近的标签。液滴可拖出两端一段距离并回弹。
- **动画**：到位后收拢的果冻回弹、随速度拉伸与倾斜、经过标签时轻震、标签随液滴靠近放大变色、
  按下时的玻璃折射、松手时底栏轻微下沉。
- **配色**：浅色与深色主题改为中性灰白/深灰底色加蓝色强调色；纯黑模式同步。
- **开关**：设置 → 主题 →「液态玻璃底栏」，关闭后恢复原 Material 底栏。Android 12 以下该效果
  不可用，自动使用原底栏。
- **说明**：仅底栏使用液态玻璃；工坊切换条、卡片、对话框未改动。

### 8.18 v0.0.29 更多页面的玻璃切换条、磨砂卡片与插件过渡

- **玻璃切换条**：工坊页（已安装/浏览）、ADB 页（内置工具/ADB Shell）、Fastboot 页（操作/Shell）、
  scrcpy 页（配置/日志/录制）顶部的标签栏改为与底栏同款的液态玻璃胶囊。切换条叠在页面上方，与底栏
  共用同一份页面背景；手势与底栏相同（按下即液滴跟随，松手才切换）。
- **切换条外观**：标签后不再绘制白色底板、高光层和阴影，标签与液滴直接浮在页面上。
- **磨砂卡片**：设置分组、ADB 设备连接卡、内置工具条目、Fastboot 条目与状态卡、scrcpy 配置卡、
  工坊插件卡片与浏览卡片统一为静态磨砂样式（半透明底色、顶边高光、细边框、窄阴影）。卡片背后是
  纯色背景，因此不做背景采样，无额外性能开销。
- **列表滚动**：ADB 内置工具、Fastboot 操作、工坊已安装、设置四个列表的边距移到滚动内容上，
  内容滑到栏下方被玻璃模糊，不再被空白带切断。
- **后台插件**：移除“正在后台运行”提示条；“继续”“退出”按钮显示在对应插件卡片的标题行。
- **插件过渡**：进入插件时从卡片位置以圆形展开铺满屏幕；退出或转入后台时以圆形收回到卡片位置。
- 关闭「液态玻璃底栏」后，以上切换条恢复为原来的标签栏；Android 12 以下同样使用原标签栏。

### 8.19 v0.0.30 内部页面卡片、对话框背景模糊与 `dioxamine.ui` 接口

- **卡片与对话框**：内置工具内部页面的卡片统一为磨砂样式（scrcpy 投屏上的触控提示与 Shell 输入条
  除外）。对话框弹出时，身后的内容由系统做“窗口后方模糊”（Android 12+，跟随系统设置）。
- **`dioxamine.ui` 接口（按需调用）**：详见 13.6。应用不会自动向插件页面插入任何组件样式；插件调用
  后才会加载对应样式。

### 8.20 v0.0.31 九头蛇工坊插件仓库

- **两个仓库**：工坊顶部的「浏览」改名为「仓库」。仓库页可切换「原版仓库」（原作者的插件）与
  「九头蛇工坊」（专为九头蛇增强版制作的插件）。两个仓库各自缓存和刷新，应用记住上次的选择；
  默认显示「九头蛇工坊」。
- **九头蛇工坊仓库**：<https://github.com/1248331222/Hydra-workshop-plugins>，索引为其中的
  `index.json`，格式与原版仓库相同。
- **提交插件**：通过在仓库中发起「插件提交」Issue，按模板填写。仓库页的提示条可查看收录要求与
  提交地址。
- **来源标记**：九头蛇工坊中的插件在卡片上带有「九头蛇工坊」标记。
- **更新检查**：仍支持每个插件自带的 `updateJson` 更新地址；v0.0.34 起还会对比两个
  仓库的 `index.json`，仓库版本 `versionCode` 高于已安装版本时在已安装卡片显示更新提示。

### 8.20 v0.0.18 的“创意工坊”界面更名

v0.0.18 将底部 tab 和用户可见的插件模块文案更名为 **创意工坊**：

- 底部 tab 使用原创“创意”图标，短标签为“工坊”，整体显示为创意工坊。
- 页面标题、空状态、设置项、权限入口、安装/更新/卸载提示等均使用“创意工坊”。
- 内部类名、`plugin.json`、权限 key、`dioxamine.*` API 名称和插件运行器不因
  UI 更名而变化；现有插件无需修改即可继续运行。
- 8 种界面语言同步更新。

---

### 8.21 v0.0.34 性能优化：`payloadToSuper`、压缩 ZIP payload 与 `zipPack auto`

#### `payloadToSuper(options)`

把 OTA `payload.bin` 中的逻辑分区**直接写入 `super.img`**，不再先写逻辑分区
`.img` 再被 `superPack` 读回；物理分区仍按 `payloadExtract` 语义输出到 `destDir`。
相同参数和分区顺序下生成的 `super.img` 与“`payloadExtract` → `superPack`"
逐字节等价。

```javascript
const result = await dioxamine.archive.payloadToSuper({
  otaPath: "/sdcard/Download/ota.zip",      // 或直接 payload.bin；兼容别名 path
  destDir: "/sdcard/Download/out",          // 物理分区输出目录；有物理分区时必填
  outputPath: "/sdcard/Download/super.img",
  superSize: 0x2C0000000,
  slot: "a",                                // 仅支持 a
  groupMaxA: 0x2C0000000,
  groupMaxB: 0x2C0000000,
  metadataMaxSize: 65536,
  metadataSlotCount: 3,
  logicalBlockSize: 4096,
  headerVersion: "10.2",
  virtualAb: true,
  sparse: true,
  verify: true,
  overwrite: true,
  logicalPartitions: ["system", "vendor"],  // 必填且非空；按此顺序布局
  physicalPartitions: ["boot", "vbmeta"],   // 省略=提取除逻辑分区外的全部；[]=不提取
  threads: 0,                               // 0=自动，最多 4
  taskId: "ota-to-super",                   // 可选
  onProgress: p => {}
});
```

返回：

```javascript
{
  taskId: "archive-…",
  path: "/sdcard/Download/super.img",
  size: 123456789,
  rawSize: 11811160064,
  sparse: true,
  chunks: 42,
  totalBlocks: 2883584,
  sha256: "…",
  physical: [
    { name: "boot", path: "/sdcard/Download/out/boot.img", size: 67108864, sha256: "…" }
  ],
  partitions: [
    {
      name: "system",
      superName: "system_a",
      slot: "a",
      startSector: 2048,
      sectors: 1048576,
      bytes: 536870912,
      sha256: "…"
    }
  ],
  skipped: [],           // overwrite=false 时已存在而跳过的物理分区
  warnings: [],
  threads: 4
}
```

- 逻辑/物理分区名不能重叠，且必须存在于 payload；`logicalPartitions` 不能为空。
  物理分区输出沿用 `.part` 临时文件、哈希校验、失败/取消清理；`overwrite: false`
  时已存在的物理分区记入 `skipped`。
- 逻辑分区不创建任何中间 `.img`；`destDir` 中只会有需要提取的物理分区镜像。
- operation 的 `data_sha256_hash` 与整分区 `new_partition_info.hash` 始终校验
  （`verify: false` 时跳过比对但仍在结果返回计算值）；`verify: true` 额外做
  metadata/sparse 结构校验。super 的 `sha256` 在写入后顺序读回计算。
- 进度阶段：`checking` →（压缩 ZIP 时 `preparingPayload`）→ `extracting`
  （物理）/`packing`（逻辑）→ `verifying` → `done`；字段与 8.7 一致。
- 取消/失败/哈希不匹配会清理 `.part`、未完成 super 与解压出的临时 payload，
  不删除源 OTA，也不留下可被误用的最终文件。
- 错误码沿用 `INVALID_PAYLOAD`、`UNSUPPORTED_PAYLOAD`、`HASH_MISMATCH`、
  `INVALID_SUPER`、`INVALID_ARGUMENT`、`OUTPUT_EXISTS`、`OUTPUT_EXISTS`、
  `IO_ERROR`、`CANCELLED`。

#### ZIP 内压缩 payload

`payloadInspect` 新增 `payloadCompression`（`stored`/`deflated`/`other`）与
`payloadStored`（布尔）。DEFLATED/其它压缩 entry 的 `payloadExtract` 与
`payloadToSuper` 会先解压到宿主私有临时目录再并行提取，进度新增
`preparingPayload` 阶段；`getHostCapabilities().archive.payloadCompressedZip`
为 `true`。STORED 与直接 `payload.bin` 行为不变。

#### `zipPack` 的 `auto` 压缩

`compression: "auto"` 按扩展名对疑似不可压缩文件（`.img`、`.raw`、`.zip`、
`.apk`、`.gz`、`.xz`、`.zst`、`.bz2`、`.7z`、`.rar`、`.jpg`、`.jpeg`、`.png`、
`.webp`、`.mp4`、`.so`、`.dex`、`.odex`、`.vdex`、`.apex`）使用 store，
文本等其它文件使用 deflate；默认仍为 `deflate` level 1。结果增加
`storedEntries`/`deflatedEntries`，能力清单 `zipCompression` 增加 `auto`。

### 8.22 v0.0.34 工坊插件更新提示

- 已安装插件会对比九头蛇工坊与原版仓库的 `index.json`：仓库条目的 `id` 与已安装插件一致且
  `versionCode` 更大时，在“已安装”卡片显示“更新可用 vX”行与更新按钮。
- 两个仓库都有同一插件时取最高 `versionCode`；`versionCode` 相同时优先九头蛇工坊
  （`index.json` 的字段与原版仓库一致：`id`、`name`、`version`、`versionCode`、`download`、
  `changelog` 等）。
- 插件自带的 `updateJson` 与仓库索引同时提供更新时同样取最高 `versionCode`（平手优先自更新源）。
- 底部“创意工坊”tab 显示可更新插件数量角标（超过 99 显示 `99+`）。
- 进入工坊会自动检查仓库索引：缓存为空或超过 30 分钟时后台刷新，失败时保留缓存结果；
  仓库页手动刷新后也会重新计算更新提示。
- 更新安装前会读取更新包内的 `plugin.json`，若相对当前已安装版本新增了权限，会弹出确认弹窗
  列出新增权限；用户取消则返回 `PermissionDenied`，不会安装。
- 插件发布新版本时请同步更新仓库 `index.json` 中对应的 `version`、`versionCode` 与
  `download` 地址，否则已安装用户不会收到仓库更新提示。

## 9. 网络 API：dioxamine.http

**权限**：`common: ["network"]`

### 9.1 `fetch(url, options)`

```javascript
const res = await dioxamine.http.fetch("https://api.example.com/data", {
    method: "GET",                       // GET/POST/PUT/PATCH/DELETE/HEAD
    headers: { "User-Agent": "Dioxamine-Plugin" },
    body: JSON.stringify({ a: 1 }),      // POST/PUT/PATCH
    timeoutMs: 15000,                    // 1s–60s
    responseType: "base64"               // 可选，二进制响应
});
const data = await res.json();          // text() / json() / arrayBuffer()
```

返回：`status`、`statusText`、`headers`、`data`、`encoding`、`text()`、`json()`、
`arrayBuffer()`。二进制响应上限 32 MB；更大文件用 `download()`。

- 仅允许 `http://` / `https://`；
- 允许局域网和 `127.0.0.1`；
- 禁止云元数据地址（`169.254.169.254` 等）。

### 9.2 `download(url, destPath, options)`

```javascript
const result = await dioxamine.http.download(
    "https://example.com/firmware.zip",
    "/sdcard/Download/firmware.zip",
    {
        headers: { "User-Agent": "Dioxamine-Plugin" },
        overwrite: true,
        timeoutMs: 30000,               // 1s–300s
        onProgress: p => console.log(p.downloaded, "/", p.total)
    }
);
console.log(result.path, result.bytes, result.sha256);
```

返回 `{ status, path, bytes, total, sha256, contentType }`。流式写入 `.part`
临时文件，完成后改名；SHA-256 边下边算。沙盒外路径需 `storage` 与系统授权。

---

## 10. Fastboot API

**权限**：`fastboot: ["fastboot"]`；沙盒外文件路径还需 `storage`。

### 10.1 基础方法

| 方法 | 说明 | 返回 |
| --- | --- | --- |
| `getActiveDevice()` | 当前连接状态 | `{ connected:false }` 或 `{ connected:true, id, label, deviceName }` |
| `getVariable(name)` / `getVar` | 读取单个变量（JS 已解包） | `string` |
| `getAllVariables()` / `getAllVars` | 全部变量 | `{ [name]: value }` |
| `rawCommand(cmd)` | 原始 wire 命令 | `{ response, info[] }` |
| `erase(partition)` | 擦除 | 同 `rawCommand` |
| `setActiveSlot(slot)` | 切换槽位 | 同 `rawCommand` |
| `continueBoot()` / `shutdown()` | 继续启动 / 关机 | 同 `rawCommand` |
| `setLockMode(mode)` | `lock/unlock/lock_critical/unlock_critical` | 同 `rawCommand` |
| `reboot(target)` | 重启 | `{ success:true }` |
| `flash(partition, requestId, onProgress)` | SAF 文件刷写 | `{ success, bytesTransferred, info[] }` |
| `flashFile(partition, path, onProgress, options?)` | 宿主路径刷写 | `{ success, bytesTransferred, warnings }`（带 options 时）或旧返回 |
| `boot(requestId, onProgress)` | SAF 临时启动 | `{ success, bytesTransferred, info[] }` |
| `bootFile(path, onProgress, options?)` | 宿主路径临时启动 | `{ success, bytesTransferred }` |
| `stage(requestId)` / `stageData(base64)` | 暂存到 RAM | `{ success, bytesTransferred, response, info[] }` |

进度回调：`{ current, total, percentage, status }`。
旧版 3 参数 `flashFile` 和 2 参数 `bootFile` 行为不变。

### 10.2 `fastboot.exec(argv, options)`

AOSP fastboot CLI 语义：

```typescript
dioxamine.fastboot.exec(
    argv: string[] | string,
    options?: {
        dryRun?: boolean,
        chunkSize?: number,
        onOutput?: (text: string) => void,
        onProgress?: (p: { current:number, total:number, percentage:number, status:string }) => void
    }
): Promise<{
    exitCode: number,
    stdout: string,
    stderr: string,
    steps: string[],
    warnings: string[],
    dryRun?: boolean
}>
```

- `argv` 为数组或一行命令；支持单/双引号、反斜杠转义；开头 `fastboot` 可省略。
- `dryRun: true` 仅解析并返回步骤，不连接、不修改设备。
- 设备返回 FAIL 时 `exitCode = 1`，设备消息进 `stderr`，Promise 仍 resolve。
- 解析/权限/设备/IO 错误 reject，带稳定 `code`。
- 一条 `exec` 内步骤串行执行，并占用宿主 Fastboot 操作互斥锁。
- `onOutput` 流式接收步骤、INFO 和设备输出；`onProgress` 接收刷写/读取进度。

```javascript
const result = await dioxamine.fastboot.exec(
  "fastboot --disable-verity --disable-verification -S 64M flash vbmeta /sdcard/Download/vbmeta.img",
  { onOutput: t => console.log(t), onProgress: p => console.log(p.percentage + "%") }
);
if (result.exitCode !== 0) console.error(result.stderr);
```

#### 支持的 flag（必须写在命令前）

| Flag | 行为 |
| --- | --- |
| `-w` | 在步骤开头插入 `erase userdata`、`erase cache`、`erase metadata` |
| `-s <serial>` | 按 id/deviceName/label 选择 Fastboot 设备 |
| `-S <size>` | 分块上限（`64M`/`4M`/`512K`/数字）；`0` 等同未指定，使用设备 `max-download-size`（AOSP `get_sparse_limit()` 语义） |
| `--slot=a` / `b` / `all` / `other` | 执行时按设备 `getvar has-slot:<partition>`、`current-slot`、`slot-count` 解析；`all` 按 `slot-count` 展开，`other` 取当前槽的下一槽；`has-slot` 不支持时视为无槽位 |
| `--set-active=a` / `b` / `other` | 插入 `set_active`，位置在第一个 `reboot` 之前；`other` 在执行时用 `current-slot` + `slot-count` 解析 |
| `-a` | 等价 `--set-active`，槽位取 `--slot` |
| `--disable-verity` | 刷前改写 vbmeta flags bit0 |
| `--disable-verification` | 刷前改写 vbmeta flags bit1 |
| `--force` | 跳过分区大小检查与逻辑分区的 fastbootd 门控（AOSP `FlashTask`） |
| `--skip-reboot` | 不追加 `flashall` / `update` 之后默认的 `reboot system` |
| `--skip-secondary` | 不刷 `*_other.img` 到副槽 |
| `--exclude-dynamic-partitions` | 跳过 `super_empty.img` 中标记为动态（逻辑）的分区镜像 |
| `--disable-fastboot-info` | 接受；本客户端不解析 `fastboot-info.txt` |
| `--disable-super-optimization` | 接受；始终走普通刷写路径 |
| `--fs-options <opts>` | 接受兼容，忽略（不内置文件系统生成器） |
| `-b <addr>` / `--base <addr>` | boot 镜像基址（十六进制） |
| `-c <cmdline>` / `--cmdline <cmdline>` | boot 镜像命令行 |
| `--kernel-offset` / `--ramdisk-offset` / `--second-offset` / `--tags-offset` / `--dtb-offset` | boot 镜像加载偏移（十六进制） |
| `--page-size <size>` | header v0-v2 页大小（默认 2048） |
| `--header-version <n>` | boot header 版本 0-4 |
| `--os-version <ver>` | `MAJOR[.MINOR[.PATCH]]` |
| `--os-patch-level <YYYY-MM-DD>` | 安全补丁级别 |
| `--dtb <file>` | DTB 镜像，仅 header v2 |
| `--ramdisk <file>` | 重打包用 ramdisk |
| `--board <name>` | boot 镜像 board 名（旧版 header） |

不传 `--slot` 时，执行层会按 AOSP 语义对 `has-slot=yes` 的分区自动补 `current-slot` 后缀；`dryRun` 不连接设备，因此 `other` 或隐式当前槽只返回基础分区名。

#### 支持的命令

`flash <partition> [file]`（省略文件名时刷入设备上已 `stage`/`download` 的镜像）、`erase <partition>`、
`format[:fs[:size]] <partition>`、
`reboot [system|bootloader|recovery|fastboot]`、任意 `reboot-<target>`（如 `reboot-edl`）、`set_active <slot>`、`getvar <name|all>`、`oem <args>`、
`flashing <lock|unlock|lock_critical|unlock_critical|get_unlock_ability>`、
`gsi <args>`、`delete-logical-partition <name>`、
`create-logical-partition <name> <size>`、
`resize-logical-partition <name> <size>`、`update-super <name>[:wipe]`、
`snapshot-update <cancel|merge>`、`fetch <partition> <destPath>`、
`stage <file>`、`boot [kernel [ramdisk [second]]]`（无参数启动已 stage 镜像）、
`flash:raw <partition> <kernel> [ramdisk [second]]`、
`flashall [directory]`、`update <zip>`、`continue`、`shutdown`。

#### 明确不支持（报 `UNSUPPORTED_ARG`，错误带名称）

- `devices`（用 `fastboot.listDevices()`）
- PC 专属：`-p`、`-i`、`-n`、`-u`、`-l`、`--unbuffered`、`--wipe-and-use-fbe`
- 任何未知 option/command

#### 刷写前检查（preflight）

`flash` / `flashFile` 在发送 `download:` 前会先查询设备：

- `getvar partition-type:<partition>` 与 `getvar partition-size:<partition>`：两者都失败时按分区不存在处理，报 `PARTITION_NOT_FOUND`。
- 逻辑分区门控：`getvar is-logical:<partition>` 为 `yes` 但 `getvar is-userspace` 不是 `yes` 且未传 `--force` 时，报 `FASTBOOTD_REQUIRED`，提示先执行 `fastboot reboot fastboot` 进入 fastbootd。
- 大小检查：镜像展开大小（sparse 按 `total_blocks * block_size`，raw 按文件长度）大于 `partition-size` 且未传 `--force` 时，报 `IMAGE_TOO_LARGE`；逻辑分区由 fastbootd 调整大小，不做大小检查。
- `partition-size` 按 AOSP `fb_fix_numeric_var()` 解析：无 `0x` 前缀时按十六进制处理（例如 `4000000` 表示 `0x4000000` = 64 MiB，而不是 4,000,000 字节）。
- 设备未报告 `partition-size` 时跳过大小检查并输出 warning。

#### `--disable-verity` / `--disable-verification` 的真实行为

1. 文件头 `AVB0` → 独立 vbmeta。
2. 文件头 `ANDROID!` → boot 类镜像；若末尾 64 字节是 `AVBf` footer，
   读取 `vbmeta_offset` / `vbmeta_size` 定位内嵌 vbmeta。
3. 修改 vbmeta 头 offset 120 的 32 位 flags 低字节：bit0=disable-verity，
   bit1=disable-verification。
4. v0.0.16 起只在发送过程中替换这几个字节，不再把整份镜像复制到缓存目录，
   也不修改源文件。
5. 起作用范围严格按 AOSP 的 `EndsWith` 规则：只有分区名以 `vbmeta`、`vbmeta_a`、
   `vbmeta_b` 结尾才改写（例如 `vbmeta`、`vbmeta_a`、`guest_vbmeta_b`）；
   `vbmeta_system` 不匹配。设备没有 vbmeta 分区时，才回退改写
   `boot`/`boot_a`/`boot_b` 的内嵌 vbmeta。其它分区带这两个参数会忽略并按原文件
   刷写，并通过 `warnings`/`stderr` 说明未改写。
6. 改写 flags 时只对低字节按位 OR，保留镜像中已有的其它 flags 位。

#### boot 镜像重打包（`boot` / `flash:raw` / `bootFile`）

`boot KERNEL [RAMDISK [SECOND]]` 与 `flash:raw PARTITION KERNEL [RAMDISK [SECOND]]`
按 AOSP `LoadBootableImage()` 处理：

- `KERNEL` 以 `ANDROID!` 开头时视为已是 boot 镜像：原样使用，`--cmdline`/`-c`
  原地改写 header（v0-v2 偏移 64，v3+ 偏移 44）；同时给 ramdisk 会报
  `BOOT_IMAGE_INVALID`。
- 否则按 `mkbootimg` 语义生成 header v0-v4 的 boot 镜像，默认值与 AOSP fastboot 一致：
  base `0x10000000`、kernel offset `0x8000`、ramdisk offset `0x01000000`、
  second offset `0x00f00000`、tags offset `0x100`、dtb offset `0x01100000`、
  page size 2048。
- header v0-v2 按页对齐，`id[]` 保持全零（与 AOSP fastboot 的
  `bootimg_utils.cpp` 一致）；v3/v4 固定 4096 页，不允许 second/dtb。
- `--dtb` 仅 header v2 可用。
- 生成的镜像写到缓存临时文件，刷写/启动后删除。`flash:raw` 忽略
  `--disable-verity`/`--disable-verification` 并警告（AOSP 原样刷入）。

#### 更新包（`flashall` / `update <zip>`）

- `update <zip>` 打开 zip；`flashall <directory>` 读取本地目录（Android 没有
  `ANDROID_PRODUCT_OUT`，必须显式给目录；`update` 也必须给 zip 路径）。
- 必须有 `android-info.txt`，按 AOSP `CheckRequirements()` 规则校验
  （`require`/`reject`、`require-for-product`、`product`/`board` 别名、`|` 多选、
  末尾 `*` 前缀匹配、`partition-exists`）。不满足且未传 `--force` 报
  `ANDROID_INFO_MISMATCH`；`partition-exists` 会强制对应镜像必选，并对未知分区名报错。
- 镜像顺序遵循 AOSP `images` 表：先 boot-critical 分区，再在存在
  `super_empty.img` 时执行 `update-super`，然后普通 OS 分区。`*_other.img`
  在未传 `--skip-secondary` 时刷到副槽。`bootloader.img`、`cache.img`、
  `radio.img`、`super.img`、`userdata.img`（`ImageType::Extra`）不参与
  `flashall`/`update`。
- 通过 `super_empty.img` 的 liblp metadata 判断动态分区。设备不在 fastbootd
  时先重启进入 fastbootd 并等待重新连接，再刷动态分区（除非 `--force`）。
  每个动态分区在首次刷写前先 resize 到 0（AOSP `AddResizeTasks`）。
- 设备支持 A/B 时先 `set_active`；`snapshot-update-status` 非 `none` 时先取消快照。
- `--skip-reboot` 抑制 `flashall`/`update` 后默认追加的 `reboot system`。
- `--disable-fastboot-info`、`--disable-super-optimization` 仅接受，不解析
  `fastboot-info.txt`，始终走普通路径。

#### `format[:fs[:size]] <partition>`

按 AOSP `fb_perform_format()`：

- 查询 `partition-type:<partition>` 与 `partition-size:<partition>`，可覆盖
  `fs` 与 `size`（与设备不一致时警告）。
- 只支持 `ext4` 与 `f2fs`，其它类型报 `FORMAT_UNSUPPORTED`。
- 从 `PATH` 查找 `mke2fs` / `make_f2fs`（参数与 AOSP `fs.cpp` 一致，包括
  `erase-block-size` / `logical-block-size` 的 stride 计算）生成镜像后刷入。
  App 不内置这两个程序；找不到时报 `FORMAT_UNSUPPORTED`，不会假装已格式化或降级为 erase。

### 10.3 参数化 flashFile / bootFile

`fastboot.flashFile(partition, path, onProgress, options?)`

```javascript
{
  maxChunkSize?: number | string,   // 字节或 "64M"/"4M"/"512K"
  prefixParams?: string | string[], // 例如 "--disable-verity --disable-verification"
  disableVerity?: boolean,
  disableVerification?: boolean,
  slot?: "a" | "b" | "all" | "other",
  serial?: string,
  force?: boolean
}
```

- 未知 option 键报 `UNSUPPORTED_ARG`，不会忽略。
- `maxChunkSize` 透传到 `FastbootClient.flash` 的分块上限。
- `prefixParams` 与 `exec` 共用解析。
- `serial` 选择 Fastboot 设备。
- `slot` 支持 `a`/`b`/`all`/`other`；`other` 与未指定槽位时的当前槽在执行时由设备解析。
- `force` 跳过刷前分区大小检查。
- 大镜像按路径分块读取，不把内容传进 JS。

`fastboot.bootFile(path, onProgress, options?)`

```javascript
{
  base?: string,
  cmdline?: string,
  dtb?: string,
  ramdisk?: string,
  serial?: string     // 选择设备
}
```

`base`/`cmdline`/`dtb`/`ramdisk` 使用与 `boot`/`flash:raw` 相同的 boot 镜像重打包逻辑；
`getHostCapabilities().fastboot.bootOptions` 为 `true`。

### 10.4 取消

`fastboot.cancel()`

- 取消正在进行的 `exec`、`flashFile`、`bootFile`、`stageFile`、`fetch`；
- 在分块/命令之间检查取消；等待设备写盘时取消会中断当前 USB 连接；
- 已写入设备的单个 USB chunk 无法回滚，设备通常需要重新连接；
- 当前调用 reject，`code = "CANCELLED"`；
- 操作结束后取消标志清除，下一次操作正常。

### 10.5 暂存与读取

- `fastboot.stageFile(path, onProgress)` → `{ success, bytesTransferred }`，不经过 Base64。
- `fastboot.fetch(partition, destPath?, onProgress)` →
  `{ success, path, bytes }`；省略 `destPath` 时写到 App 缓存并返回路径；
  写共享存储需 `storage` 与系统授权。读取按 AOSP 规则先查询 `max-fetch-size` 和
  `partition-size`，再循环发送 `fetch:<partition>:<offset>:<size>` 直到完成；
  设备未报告 `max-fetch-size` 时明确返回不支持。

### 10.6 设备连接管理

Fastboot：

```javascript
await dioxamine.fastboot.listDevices();
await dioxamine.fastboot.selectDevice(id);
await dioxamine.fastboot.connectTcp(host, port?); // 默认 5554
await dioxamine.fastboot.disconnect(id?);
await dioxamine.fastboot.waitForDevice(30000, target?);
```

- `listDevices()` 返回
  `{ supported, activeDeviceId, devices: [{id,serial,label,deviceName,transport,mode,state,connected,maxDownloadSize}] }`。
- `selectDevice(id)` 按 id/deviceName/label 匹配。
- `disconnect` 不传 id 关闭当前会话；传 id 断开/移除指定设备。
- `waitForDevice` 等待设备连接成功，超时 reject `TIMEOUT`。
- **限制**：Fastboot 同时只维护一个活动会话；切换设备会关闭旧会话，
  新设备未连接时后续刷写报 `NO_DEVICE`。
- 运行页未绑定 Fastboot 控制时，这些方法返回 `{ supported:false, reason }`，
  能力清单对应字段为 `false`。

### 10.7 宿主能力清单

`await dioxamine.getHostCapabilities()`：

```json
{
  "appVersionCode": 10037,
  "appVersionName": "0.0.37",
  "applicationId": "io.github.rhythmcache.dioxamine.enhanced",
  "fastboot": {
    "exec": true,
    "flashOptions": true,
    "bootOptions": true,
    "flashRaw": true,
    "updatePackages": true,
    "format": true,
    "listDevices": true,
    "selectDevice": true,
    "connectTcp": true,
    "disconnect": true,
    "waitForDevice": true,
    "cancel": true,
    "stageFile": true,
    "fetch": true,
    "verityRewrite": true,
    "supportedCommands": ["..."],
    "supportedFlags": ["..."]
  },
  "adb": {
    "listDevices": true,
    "selectDevice": true,
    "connectTcp": true,
    "disconnect": true,
    "waitForDevice": true
  },
  "archive": {
    "payloadInspect": true,
    "payloadExtract": true,
    "payloadToSuper": true,
    "payloadCompressedZip": true,
    "superPack": true,
    "cancel": true,
    "zipPack": true,
    "payloadCompression": ["none", "bzip2", "xz", "zstd"],
    "superSparse": true,
    "zipCompression": ["store", "deflate", "auto"],
    "zipLevels": [1, 2, 3, 4, 5, 6, 7, 8, 9],
    "zipDefaultLevel": 1,
    "zipThreads": 4,
    "payloadThreads": 4
  },
  "wireless": {
    "pairing": true,
    "pairingSession": true,
    "notificationInput": true,
    "discoverPairing": true,
    "selfConnect": true,
    "openSettings": true,
    "requestPermissions": true
  }
}
```

请优先用方法存在性和该能力对象做降级；连接控制字段可能因运行页绑定情况为 `false`。

---

## 11. ADB API

**权限**：按方法分别需要 `shell` / `push` / `pull` / `install` / `forward` /
`reverse`；原有 ADB 连接管理方法需要 `shell`。
本机无线调试 API 位于 `dioxamine.adb.wireless`，需要 `common: ["wireless"]`，
不需要 `shell`。详见 11.4。

### 11.1 基础方法

```javascript
const device = await dioxamine.adb.getActiveDevice();
// { connected:true, id, label, model, androidVersion, apiLevel, uniqueId, isRoot,
//   transport, mode, supportsShellV2 } 或 null

const result = await dioxamine.adb.shellExec("getprop ro.product.model");
// { exitCode, stdout, stderr }

const session = await dioxamine.adb.openInteractiveShell();
// { sessionId, onData(fn), onClose(fn), write(base64), resize(cols, rows), close() }

await session.write(dioxamine.utf8ToBase64("ls\n"));
```

- `pull(remotePath, requestId)` → `{ bytesTransferred }`
- `push(localRequestId, remotePath)` → `{ bytesTransferred }`
- `forwardAdd(local, remote)` / `reverseAdd(remote, local)`
- `forwardRemove(local)` / `reverseRemove(remote)`

端口转发与 SAF 文件流都可用；`requestId` 来自 `requestFilePicker`。

### 11.2 连接管理

```javascript
await dioxamine.adb.listDevices();
// { supported, activeDeviceId, devices:[{id,serial,label,deviceName,transport,mode,state,model?,androidVersion?,apiLevel?}] }

await dioxamine.adb.selectDevice(id);
await dioxamine.adb.connectTcp(host, port?); // 默认 5555
await dioxamine.adb.disconnect(id?);
await dioxamine.adb.waitForDevice(30000, target?);
```

- ADB 支持多设备并存，`selectDevice` 只切换 active client；
- 未绑定 ADB 控制时返回 `{ supported:false, reason }`；
- `waitForDevice` 超时 reject `TIMEOUT`。

### 11.3 端口转发示例

```javascript
await dioxamine.adb.forwardAdd("tcp:8080", "tcp:8080");
const res = await dioxamine.http.fetch("http://127.0.0.1:8080/status");
```

插件会话结束时端口映射自动清理。

### 11.4 本机无线调试：`dioxamine.adb.wireless`

**权限**：`common: ["wireless"]`。`plugin.json` 示例：

```json
{
  "permissions": {
    "common": ["wireless"]
  }
}
```

**输入方式：仅通知栏**。v0.0.10 起 App 不再创建悬浮窗，也不再声明/申请
`SYSTEM_ALERT_WINDOW`（显示在其他应用上层）。Android 11+ 设置页会隐藏第三方
悬浮窗，因此本 App 不使用悬浮窗，请使用通知栏输入并保持开发者选项和系统配对弹窗在前台。

**适用系统**：Android 11（API 30）及以上。传输基于系统无线调试的 TLS 配对协议
（SPAKE2 + TLS），与手动配对共用 App 的 ADB 密钥。

**重要前提**：配对码和配对端口由系统页面
「设置 → 开发者选项 → 无线调试 → 使用配对码配对设备」临时生成。
**该弹窗必须保持打开，并在此后提交配对码**；离开页面、关闭弹窗或超时后配对码失效。
普通 App 无法读取、延长或重开系统配对弹窗。通知栏方式只是让你无需切回本 App 输入，
避免弹窗被销毁；不能使过期配对码继续有效。配对码只用于本次内存会话，不写日志、不落盘。

**能力探测**：

```javascript
const w = dioxamine.adb.wireless;
if (w && typeof w.startSession === "function") {
    // 使用 v0.0.10 无线调试 API
}
const caps = await dioxamine.getHostCapabilities();
if (caps.wireless && caps.wireless.pairingSession) { /* ... */ }
```

#### 11.4.1 `status()`

```javascript
const status = await dioxamine.adb.wireless.status();
// {
//   supported: true,
//   notificationPermission: true,
//   wifiIp: "192.168.1.23",        // 可能缺省
//   localhostConnected: false,
//   connectPort: 37123,             // 可能缺省
//   pairingPort: 41235,             // 仅活跃会话探测到时存在
//   sessionActive: true,
//   sessionId: "pair_ab12cd34"      // 活跃会话时存在
// }
```

- `notificationPermission` 是 Android 13+ 通知权限状态；Android 12 及以下视为已授予。
- `connectPort` 可能来自活跃会话，也可能来自本机探测（`service.adb.tls.port`、
  `service.adb.tcp.port`、5555、5557–5585）。
- `pairingPort` 只在活跃配对会话中曾经探测到时才有值，不会永久保存。
- 同一时间只有一个配对会话；启动新会话会取消旧会话。

#### 11.4.2 `discoverPorts(options?)` / `discoverPairing(options?)`

```javascript
const result = await dioxamine.adb.wireless.discoverPorts({
    timeoutMs: 3000,       // 500–15000，默认 3000
    includeConnect: true   // false 时只扫描配对服务
});
// {
//   candidates: [{ host, port, serviceName, serviceType, deviceId, isSelf }],
//   connectCandidates: [{ ... }],
//   pairingPort: 41235,    // 可能缺省
//   connectPort: 37123     // 可能缺省
// }
```

- `candidates` 只包含 `_adb-tls-pairing._tcp` 的配对候选。
- `connectCandidates` 包含 `_adb-tls-connect._tcp` 以及本机 TCP 探测结果。
- `isSelf` 表示候选地址是否属于本机；自连只应使用 `isSelf: true` 的候选。
- `discoverPairing(options?)` 等同于 `discoverPorts({...options, includeConnect:false})`。
- 只通过 mDNS 与已发现的本机端口探测，**不做全端口扫描**。
- 部分设备/ROM 可能发现不到本机自身广播；此时用户需在通知栏输入端口。

#### 11.4.3 通知栏交互式配对

```javascript
await dioxamine.adb.wireless.requestPermissions({
    notification: true,
    timeoutMs: 60000
});

const started = await dioxamine.adb.wireless.startSession({
    port: 0,               // 0/省略 = 自动探测；也可直接指定系统弹窗显示的端口
    autoConnect: true,     // 配对成功后自动连接
    timeoutMs: 120000      // 10s–600s，默认 120s
});
// { sessionId: "pair_...", inputMethod: "notification", status: "waiting" }

await dioxamine.adb.wireless.openSettings();
// 用户手动打开「使用配对码配对设备」，保持弹窗打开，
// 然后下拉通知栏输入 6 位配对码（端口未探测到时同时输入端口）。
const result = await dioxamine.adb.wireless.waitSession(started.sessionId, {
    timeoutMs: 120000
});
// {
//   success: true, sessionId: "pair_...",
//   host: "127.0.0.1", requestedHost: "...",   // host 有值时
//   port: 41235, connectPort: 37123,
//   connectHost: "127.0.0.1", deviceId: "...",
//   codeReceived: true, connected: true, autoConnectRequested: true
// }
```

- `startSession()` **没有 `mode` 参数**；JS 传入任何 `mode` 都会被忽略。
- 必须先有通知权限；无权限时 `startSession()` reject `PERMISSION_DENIED`。
- 通知栏会显示「输入配对码」；端口未探测到时另显示「输入配对端口」动作。
- 通知栏输入框只在会话处于 `waiting` 时出现；开始配对后输入动作消失。
- 同一时间只能有一个会话。`waitSession()` 超时只停止等待，不会取消会话，需要时调用
  `cancelSession(sessionId)`。配对码格式合法不代表配对码正确。

**插件自定义输入界面**：

```javascript
// 提交 6 位数字配对码；端口可同时给出
const accepted = await dioxamine.adb.wireless.submitCode(started.sessionId, "123456", 41235);
// { accepted: true, sessionId: "pair_..." }

// 只补配对端口（例如配对码已在通知栏输入，但端口尚未探测到）
const portAccepted = await dioxamine.adb.wireless.submitPort(41235);
// { accepted: true, sessionId: "pair_...", port: 41235 }
```

- `submitCode()` 的配对码/端口格式错误时 reject `INVALID_ARGUMENT`。
- 配对码已接受但端口未知时，会话保持 `waiting`；后续 mDNS、通知栏端口输入、
  `submitPort(port)` 或再次 `submitCode(..., port)` 可继续会话。
- `submitPort()` 只提交活跃 `waiting` 会话的端口，不重复提交配对码。

**会话状态**：

```javascript
const state = await dioxamine.adb.wireless.getSession(started.sessionId);
// {
//   sessionId, inputMethod, status,   // waiting / pairing / success / failed / cancelled
//   host, requestedHost,
//   pairingPort, connectPort, connectHost,
//   pairingCandidates: [...], connectCandidates: [...],
//   message, errorCode, deviceId, isSelf, autoConnect,
//   codeReceived, active,             // active=false 表示已结束
//   createdAt, finishedAt
// }
```

`getSession(sessionId?)` 省略或传空字符串返回当前会话；ID 不匹配返回 `null`。
`waitSession(sessionId, {timeoutMs})`：

- `status = success` → resolve 成功对象（见上）。
- `status = failed` → reject，`error.code` 为会话错误码。
- `status = cancelled` → reject `CANCELLED`。
- 等待超时 → reject `TIMEOUT`，**不会取消会话**。
- `connected` 是返回时是否已观察到 ADB 连接；即使 `autoConnect` 为 `true`，
  连接可能还在进行，插件可稍后调用 `connect()` 或等待 ADB 设备列表出现已连接项。

```javascript
await dioxamine.adb.wireless.cancelSession(started.sessionId);
// { cancelled: true }（没有匹配会话时也不会报错）
```

#### 11.4.4 直接配对：`pair(options)`

不经过 App 通知栏，由插件自己的界面收集信息：

```javascript
const paired = await dioxamine.adb.wireless.pair({
    host: "127.0.0.1",   // 默认 127.0.0.1
    port: 41235,         // 必填，系统配对弹窗显示的配对端口
    code: "123456",      // 必填，6 位数字
    timeoutMs: 15000     // 1s–60s，默认 15s
});
// { success: true, host, port, deviceId }
```

- `pair()` **不会**探测端口；`port` 必须由调用者提供。
- 配对失败 reject，错误码见下文；配对成功后不会自动连接，需要调用 `connect()`。

#### 11.4.5 连接与断开

```javascript
await dioxamine.adb.wireless.connect({
    host: "127.0.0.1",  // 省略默认本机；其他设备需显式传入
    port: 0,            // 0/省略 = 使用 status 的 connectPort
    timeoutMs: 30000    // 0.5s–60s，默认 30s
});
// { success: true, host, port, deviceId }

await dioxamine.adb.wireless.disconnect();       // 默认查找并断开本机条目
await dioxamine.adb.wireless.disconnect(id);     // 或指定 ADB 设备 id
// { disconnected: "..." }；未找到时为空字符串
```

- `connect()` 等待对应 host:port 出现在已连接 ADB 设备列表，超时 reject `TIMEOUT`；
  只匹配目标 host 和端口，不会误判其他 localhost 端口。
- `connect()` 不改变 `activeDeviceId`；切换 active device 用
  `dioxamine.adb.selectDevice(id)`（需要 `shell`）。
- `disconnect(id?)` 不传 id 时只查找本机条目，不会断开其他手机。

#### 11.4.6 设置与权限

```javascript
await dioxamine.adb.wireless.openSettings();
// { opened: true }；打开开发者选项（失败时回退系统设置）

const permissions = await dioxamine.adb.wireless.requestPermissions({
    notification: true,
    timeoutMs: 60000
});
// { notificationPermission: true }（超时时另含 timedOut:true）
```

- `openSettings()` 只打开开发者选项；「使用配对码配对设备」弹窗需要用户手动点击。
- `requestPermissions()` 只处理通知权限。**不支持悬浮窗权限**，不要传 `overlay`。
- 权限不足时 `startSession()` reject `PERMISSION_DENIED`；`pair()` 只需插件已获
  `wireless` 权限。

#### 11.4.7 自连与连接其他设备

| 场景 | `startSession` / `connect` 的 host | 端口选择规则 |
| --- | --- | --- |
| 本机自连 | 省略、`127.0.0.1`、`localhost` 或 `::1` | 只接受 `isSelf: true` 的配对/连接候选；连接端口还可回退到本机探测 |
| 连接其他手机 | 显式非回环 host | 只匹配该 host 的 mDNS 结果；**不使用**本机探测端口 |
| 显式指定端口 | `port > 0` | 该端口优先于自动探测，但仍需与所选 host 匹配 |

原有连接其他手机的二维码配对、手动配对码流程保持不变，不使用本 API。

#### 11.4.8 错误码

`wireless.*` 的 reject 使用统一错误格式（`error.code` / `error.message`）：

| code | 含义 |
| --- | --- |
| `PERMISSION_DENIED` | 插件未声明/被拒绝 `wireless`，或缺少通知权限 |
| `INVALID_ARGUMENT` | 主机、端口或 6 位配对码格式错误，或未探测到配对端口 |
| `UNSUPPORTED_ARG` | 宿主未绑定无线控制能力，或请求了已移除的悬浮窗输入 |
| `TIMEOUT` | 等待配对/连接/通知权限授权超时 |
| `CANCELLED` | 会话被取消 |
| `PAIR_CODE_REJECTED` | 设备拒绝配对码（错误或已失效） |
| `PORT_CLOSED` | 配对端口未监听，通常是系统配对弹窗已关闭 |
| `PAIR_FAILED` | 其他配对失败（协议/TLS/PeerInfo 交换） |

> `waitSession` 超时不等于取消会话；`cancelSession` 不会回滚已写入设备的 ADB 授权结果。

#### 11.4.9 安全建议

- 只在用户明确点击「本机无线调试配对」时启动会话；不要自动弹通知或请求权限。
- 不持久化配对码、不打印日志、不发送网络或写文件。
- 默认只连本机；显式连接其他 host 时请让用户确认。
- 检测到 `PORT_CLOSED` / `PAIR_CODE_REJECTED` 时，提示用户重新打开
  「使用配对码配对设备」获取新配对码和端口。
- 调用前做能力探测：`status().supported` 与 `getHostCapabilities().wireless.*`。

### 11.5 插件自更新：`dioxamine.plugin`

**权限**：`common: ["network"]`。只允许当前插件更新自己，不能更新/卸载其他插件。
更新源支持 `http://`、`https://`、`file://`、`content://` 和绝对本机路径
（例如 `/sdcard/1/1d/天树刷机/update.json`）。不传 `source` 时使用当前插件
`plugin.json` 的 `updateJson`。

```javascript
const info = await dioxamine.plugin.getInfo();
// { id, name, version, versionCode, hasUpdateJson, updateJson? }

const check = await dioxamine.plugin.checkUpdate({
    source: "/sdcard/1/1d/天树刷机/update.json" // 可省略
});
// available=true:
// { available: true, currentVersion, currentVersionCode,
//   latest: { id, version, versionCode, download, changelog?, sha256? } }
// available=false:
// { available: false, currentVersion, currentVersionCode }

const result = await dioxamine.plugin.installUpdate({
    source: "/sdcard/1/1d/天树刷机/update.json", // 可省略
    onProgress: p => console.log(p.phase, p.current, p.total)
});
// { updated: true, version: "0.4.3", versionCode: 25, restartRequired: true }

await dioxamine.plugin.cancelUpdate();
// { cancelled: true }（没有进行中的更新时为 false）
```

`installUpdate` 的流程：

1. 读取更新 JSON，要求 `id` 与当前插件一致且 `versionCode` 更高。
2. 下载 zip；若 JSON 提供 `sha256`（64 位小写十六进制）则校验。
3. 读取 zip 根目录 `plugin.json`，再次要求 `id` 一致、`versionCode` 更高。
4. **宿主弹出确认框**，显示当前版本、新版本、下载地址和新增权限；用户取消则
   reject `CANCELLED`，不会安装。
5. 复用 `PluginInstaller` 安装（路径穿越、500 MB/5000 条目限制、失败回退旧版本）。
6. 成功后提示并退出插件页；`restartRequired` 为 `true`，重新打开插件后加载新版本。

进度回调的 `phase`：`checking`、`downloading`、`verifying`、`confirming`、`installing`。
`current`/`total` 为下载字节数（未知时为 `-1`）。

**更新 JSON**：

```json
{
  "id": "io.github.tianshu.flash",
  "version": "0.4.3",
  "versionCode": 7,
  "download": "plugin.zip",
  "sha256": "2d4f83cdb849852ae54b9074e2ac80a276d974490b3e303ac4f2ba3d8e5af8eb",
  "changelog": "https://example.com/CHANGELOG.md"
}
```

- `download` 可以是绝对 http/https/file/content 地址、绝对本机路径，或相对更新
  JSON 所在位置的路径（相对路径会基于更新源解析）。
- `sha256` 可选；`changelog` 可选且仅返回 http/https 链接。

**错误码**：`PERMISSION_DENIED`、`PLUGIN_NOT_INSTALLED`、`NO_UPDATE_SOURCE`、
`INVALID_SOURCE`、`UPDATE_CHECK_FAILED`、`UPDATE_ID_MISMATCH`、`DOWNLOAD_FAILED`、
`CHECKSUM_MISMATCH`、`INVALID_UPDATE_PACKAGE`、`NO_UPDATE`、`VERSION_CHANGED`、
`INSTALL_FAILED`、`UPDATE_IN_PROGRESS`、`CANCELLED`。

**能力探测**：`getHostCapabilities().plugin.selfUpdate`；更新源类型在
`getHostCapabilities().plugin.updateSources`。

---

## 12. 临时文件：dioxamine.tempFile

**无权限要求**，首次创建会弹用户确认；会话结束时自动清理。

```javascript
const temp = await dioxamine.tempFile.create();
await temp.write(dioxamine.utf8ToBase64("hello"));
await temp.write(dioxamine.utf8ToBase64(" world"));
const size = await temp.size();
const b64 = await temp.read(0, size);
temp.seek(0);
const next = await temp.readNext(1024);
await temp.delete();
```

句柄方法：`write(base64)`、`read(offset, length)`、`size()`、`delete()`、
`seek(pos)`、`tell()`、`readNext(length)`。

小数据中转可用；GB 级镜像请用 `http.download` / `archive.extract` /
`fastboot.flashFile`，不要走 Base64。

---

## 13. UI、主题、语言与日志

### 13.1 Toast、对话框、全屏、退出

```javascript
dioxamine.showToast("已解压", "short"); // short | long

const choice = await dioxamine.showDialog({
    title: "确认删除",
    message: "删除后不可恢复",
    buttons: ["取消", "删除"]          // 1–3 个，标题 ≤100，消息 ≤1000，按钮 ≤30 字符
});
if (choice.buttonIndex === 1) {
    await dioxamine.fs.delete(path, true);
}

dioxamine.setFullScreen(true);         // 别名 fullScreen
dioxamine.exitPlugin();                // 别名 closePlugin；直接销毁插件，不弹选择框
dioxamine.openBrowser("https://example.com"); // 会先弹原生确认
```

`buttonIndex` 从 0 开始，取消/返回 -1。

v0.0.27 起：`exitPlugin()` 仍是“确定退出”，立即销毁该插件的 WebView 与会话；用户按系统
返回键时，宿主第一次弹出「离开插件」对话框，提供“后台运行”“退出插件”和“取消”；取消等于
误触，留在插件页并把返回事件转给插件（网页有历史先后退）。不再有“连按三次强制退出”。
前台插件以不透明 surface 整屏覆盖（edge-to-edge），底层内容不可见不可点；后台插件零尺寸、
INVISIBLE、清焦点，WebView/JS/桥接会话保留，切 tab 不销毁。多个插件可同时后台运行，工坊
顶部逐个列出后台插件，可继续或退出；同一时间只有一个前台插件。

### 13.2 主题与语言

```javascript
const theme = dioxamine.getTheme();    // { isDark }
dioxamine.onThemeChange(t => console.log(t.isDark));

const lang = dioxamine.getLanguage();  // { language, languageTag, isRtl, displayName }
const lang2 = await dioxamine.getLanguageAsync();
dioxamine.onLanguageChange(info => console.log(info.languageTag));

const info = dioxamine.getAppVersion();
// { versionName, versionCode, version, appName, applicationId }
```

HTML 根节点带 `lang`、`dir`、`data-dioxamine-lang`、`data-dioxamine-theme` 属性。

### 13.3 返回键 / 音量键

清单可设 `interceptBackButton` / `interceptVolumeButtons`，或运行时：

```javascript
dioxamine.onBackButton(event => {
    // event: { button, direction, action, key, keyCode, repeatCount }
});
dioxamine.onVolumeButton(event => {});
dioxamine.buttons.setIntercept({ back: true, volume: true });
const status = await dioxamine.buttons.getStatusAsync();
dioxamine.defaultBack();
```

DOM 事件：`dioxamine-back-button`、`dioxamine-volume-button`、`dioxamine-button`。
设置 `onBackButton(null)` / `onVolumeButton(null)` 关闭拦截。

v0.0.27 起，宿主统一按系统返回键：第一次弹「离开插件」对话框；取消后网页有可后退历史时
执行网页后退，否则把这次返回事件转给声明了 `interceptBackButton` 的插件。不再提供
“连按三次强制退出”。插件若需要自己的返回逻辑，继续用 `onBackButton` /
`interceptBackButton`。

### 13.4 震动 / 触觉

```javascript
dioxamine.vibrate(100);               // 1–3000 ms，默认 50
dioxamine.haptics.selection();
dioxamine.haptics.impact("medium");   // light | medium | heavy
dioxamine.haptics.notification("error"); // success | warning | error
dioxamine.haptics.cancel();
```

### 13.5 日志

```javascript
dioxamine.log.v("Tag", "message");
dioxamine.log.d("Tag", "message");
dioxamine.log.i("Tag", "message");
dioxamine.log.w("Tag", "message");
dioxamine.log.e("Tag", "message");
```

每秒最多 50 条，单条最多 2000 字符，超出的截断/丢弃。

---
### 13.6 界面主题与组件样式（`dioxamine.ui`，v0.0.30）

`dioxamine.ui` 让插件**按需**使用与应用一致的外观。不调用它，插件页面不会发生任何变化；
调用时才会加载一份样式表。所有样式都使用应用已有的 `--dioxamine-*` 颜色变量，因此自动跟随
深浅色、强调色与动态取色。

> 说明：真正的“液态玻璃”（模糊应用原生界面）无法在插件网页内实现。插件得到的是同色系的
> 磨砂样式；当应用开启了液态玻璃时，样式会额外对插件**自身页面**的内容使用背景模糊。

```javascript
// 读取主题：{ isDark, liquidGlass, colors: { accent, onAccent, background, text, surface,
//            surfaceVariant, cardBackground, outline, error, ... } }（颜色为 CSS 字符串）
const theme = dioxamine.ui.getTheme();
document.body.style.background = theme.colors.background;
document.body.style.color = theme.colors.text;

// 给已有元素套用样式：'card' | 'button' | 'tabbar' | 'switch'
dioxamine.ui.apply(document.querySelector('.info'), 'card');
dioxamine.ui.apply(document.querySelector('#ok'), 'button', { variant: 'filled' }); // 'tonal' | 'glass'
dioxamine.ui.apply(document.querySelector('#wifi'), 'switch', { checked: true, onChange: on => save(on) });

// 用自己的标签栏：直接子元素作为各个标签，返回控制器
const tabs = dioxamine.ui.apply(document.querySelector('nav'), 'tabbar', {
  index: 0,
  onSelect: i => showPage(i),
});
tabs.setIndex(2);      // 切换但不触发 onSelect
tabs.destroy();        // 移除样式与液滴

// 或者让应用生成一个与应用底栏同款的标签栏
const bar = dioxamine.ui.createTabBar({
  tabs: [{ id: 'home', label: '首页', icon: '<svg …></svg>' }, { id: 'tools', label: '工具' }],
  index: 0,
  onSelect: id => showPage(id),
});
document.body.appendChild(bar.element);

// 想自己写样式：取走样式表文本再修改
const css = dioxamine.ui.stylesheet();

// 主题变化（深浅色、动态取色）时重新读取
dioxamine.onThemeChange(() => { const t = dioxamine.ui.getTheme(); /* 更新界面 */ });
```

| 接口 | 作用 |
|---|---|
| `dioxamine.ui.getTheme()` | 读取深浅色、液态玻璃是否开启，以及主题颜色 |
| `dioxamine.ui.stylesheet()` | 返回组件样式表的文本 |
| `dioxamine.ui.apply(el, kind, options)` | 给已有元素套用 `card` / `button` / `tabbar` / `switch` 样式 |
| `dioxamine.ui.createTabBar({ tabs, index, onSelect })` | 生成与应用底栏同款的标签栏，返回 `{ element, setIndex, getIndex, destroy }` |

限制：

- `apply(el, 'tabbar')` 要求标签是 `el` 的直接子元素。
- 背景模糊依赖 WebView 对 `backdrop-filter` 与 `color-mix()` 的支持；不支持时退化为不透明底色。
- 液态玻璃关闭或系统为 Android 12 以下时，`liquidGlass` 为 `false`，样式不使用背景模糊。


## 14. 错误处理与错误码

新 API（`fs`、`archive`、`http.download`、`fastboot.exec/flashFile(options)/bootFile(options)/连接管理/...`、`wireless.*`）
的 reject 是 `Error`：

- `error.code`：稳定错误码
- `error.message`：可读消息（不含前缀）
- `error.detail`：原始文本，含 `[CODE]` 前缀

| code | 含义 |
| --- | --- |
| `NO_DEVICE` | 无活动设备，或指定 serial/设备不存在 |
| `UNSUPPORTED_ARG` | 不支持的参数/命令/选项 |
| `CANCELLED` | 操作被取消 |
| `TIMEOUT` | 等待设备或响应超时 |
| `PERMISSION_DENIED` | 插件权限未声明/被拒绝，或存储授权不足 |
| `FILE_NOT_FOUND` | 文件不存在、空文件或路径无效 |
| `INVALID_ARGUMENT` | 参数格式错误 |
| `INVALID_PAYLOAD` | payload 头、manifest、operation 或数据范围无效/截断 |
| `UNSUPPORTED_PAYLOAD` | 非完整 OTA v2，或包含不支持的增量/操作类型 |
| `HASH_MISMATCH` | payload 数据块或完整分区 SHA-256 不匹配 |
| `INVALID_SUPER` | super 参数、metadata、镜像大小或对齐不合法 |
| `OUTPUT_EXISTS` | 输出已存在且 `overwrite: false` |
| `DEVICE_FAIL` | 设备返回 FAIL |
| `PARTITION_NOT_FOUND` | 目标分区不存在（`partition-type` 与 `partition-size` 均未返回） |
| `IMAGE_TOO_LARGE` | 镜像展开大小超过分区大小，且未使用 `--force` |
| `FASTBOOTD_REQUIRED` | 目标为逻辑分区，但当前不在 fastbootd（`is-userspace` 不是 `yes`） |
| `ANDROID_INFO_MISMATCH` | `android-info.txt` 要求不满足，或 `partition-exists` 分区不可用/未知 |
| `ZIP_INVALID` | update zip 无法打开或缺少 `android-info.txt` |
| `BOOT_IMAGE_INVALID` | boot 镜像参数/格式无效（如 boot.img 同时给 ramdisk、v3+ 给 dtb） |
| `FORMAT_UNSUPPORTED` | 文件系统类型不支持，或缺少 `mke2fs`/`make_f2fs` 生成器 |
| `IO_ERROR` | 传输/文件/协议 IO 失败 |
| `PAIR_CODE_REJECTED` | 配对码被设备拒绝（通常是配对码错误或已失效） |
| `PORT_CLOSED` | 配对端口未监听，通常是系统配对弹窗已关闭 |
| `PAIR_FAILED` | 其他配对失败（协议、TLS 或 PeerInfo 交换失败） |

旧 API 仍可能返回纯字符串错误，旧插件可只读 `error.message`。统一兜底：

```javascript
async function guard(fn) {
    try {
        return await fn();
    } catch (e) {
        dioxamine.showToast(`[${e.code || "ERROR"}] ${e.message}`, "long");
        throw e;
    }
}
```

---

## 15. 实战：脚本式线刷与线刷助手

### 15.1 预览并执行脚本

```javascript
const plan = await dioxamine.fastboot.exec(
  "fastboot --disable-verity --disable-verification -S 64M flash vbmeta /sdcard/Download/vbmeta.img",
  { dryRun: true }
);
console.log(plan.steps, plan.warnings);

const caps = await dioxamine.getHostCapabilities();
if (caps.fastboot.exec) {
  const res = await dioxamine.fastboot.exec(
    ["--slot=a", "flash", "boot", "/sdcard/Download/boot.img"],
    { onOutput: t => console.log(t) }
  );
  if (res.exitCode !== 0) console.error(res.stderr);
}
```

### 15.2 解压线刷包后按分区刷写

```javascript
const roots = await dioxamine.fs.roots();
const appRoot = roots.roots.find(r => r.label === "App private files").path;

const picked = await dioxamine.requestFilePicker("open");
const pkg = await dioxamine.fs.importUri(picked.requestId, appRoot + "/package.bin");

const info = await dioxamine.archive.inspect(pkg.path);
const stats = await dioxamine.archive.extract(pkg.path, appRoot + "/extracted", {
  overwrite: true,
  onProgress: p => console.log(p.currentEntry)
});

const choice = await dioxamine.showDialog({
  title: "确认刷写",
  message: "请确认机型匹配、设备已在 Fastboot 模式连接。",
  buttons: ["取消", "开始"]
});
if (choice.buttonIndex === 1) {
  for (const image of info.images) {
    if (!image.partition) continue;
    await dioxamine.fastboot.flashFile(
      image.partition,
      stats.destDir + "/" + image.entry,
      p => console.log(image.partition, p.percentage + "%")
    );
  }
  await dioxamine.fastboot.reboot("system");
}
```

对应示例插件：`sample-plugins/flash-assistant/`。

### 15.3 注意事项

- Google 工厂包外层 `.tgz` 内含 `image-*.zip`，需二次解压；`inspect()` 会在
  `nestedArchives` 提示。
- 小米包通常是 `images/*.img`。
- `super.img` 等 GB 级镜像必须用 `flashFile`，不能读进 JS。
- 分区表、A/B 槽、vbmeta 校验因机型而异；通用插件只适合按文件名一一对应，
  复杂机型建议引导用官方脚本。
- `--disable-verity` / `--disable-verification` 会改写 vbmeta flags；
  刷前展示 `dryRun.steps` 并让用户确认。

---

## 16. 大文件与性能

| 场景 | 推荐 API | 避免 |
| --- | --- | --- |
| 下载镜像/OTA | `http.download` | `fetch` 取文本再转 Base64 |
| 解压线刷包 | `archive.extract` | 在 JS 中自己实现解压 |
| 提取 OTA payload | `archive.payloadExtract` | 把整个 OTA ZIP 解压到磁盘再处理 |
| 生成 super.img | `archive.superPack` | 在 JS 里拼接 liblp metadata |
| 刷写镜像 | `fastboot.flashFile` / `exec flash` | `stageData` 传 Base64 |
| 读取大文件 | `fs.readFile`（分块） | 一次性 `readText` |
| 写入大文件 | `fs.writeFile`（8 MB 分块） | 循环 `writeText` |
| 设备分区读回 | `fastboot.fetch(partition, destPath)` | 返回字节到 JS |

原生单次调用上限：读文件 16 MB、写文件 32 MB、`fsReadText` 4 MB。
超过请用分块 API。

Fastboot 大文件与协议（v0.0.16 起，v0.0.36 对齐 AOSP）：

- USB 写入按 16 KiB 起步、成功后放大到 64/256 KiB，失败时减半回退，接近 AOSP fastboot；1 GB 级镜像不再按 512 字节包发送。
- 刷写/擦除等待设备写盘使用长超时；`fastboot.cancel()` 可中断等待（连接需要重连）。
- 响应读取按 NUL 边界解析，支持一次读取包含多条 `INFO`/`OKAY` 等响应，以及一条响应跨多次读取的重组；`getvar` 同时接受 `OKAY<value>` 和 `INFO<key>: <value>` 两种返回值。
- 设备未报告 `max-download-size` 时不使用 256 MiB 回退，按 AOSP 直接发送原镜像；
  报告了限制且镜像超过限制时才分片。
- 超过 `max-download-size` 的 raw 镜像按 AOSP 路径处理：先按 libsparse 规则逐块分类转换为 sparse，再按 `sparse_file_resparse` 语义（含 7/8 满片边界规则）分片发送；不再使用采样跳过扫描的流式捷径。进度 total 为实际发送的 sparse 字节数。
- 逻辑分区在下载前按展开后的 `image_size` 发送一次 `resize-logical-partition`。
- raw 非逻辑分区若末尾 64 字节是 `AVBf` 且分区大于镜像，会按 AOSP 把 footer 搬到分区末尾，
  下载大小改为分区大小；sparse、逻辑分区和需要分片的镜像跳过该处理。
- `--disable-verity` / `--disable-verification` 仅作用于 vbmeta 类分区（无 vbmeta 分区时的
  `boot` 回退），不再复制整份镜像。
- UI、插件桥与 DSH 共用同一把进程级 fastboot 操作锁，避免多入口交错执行 `download → flash`。

---

## 17. 安全与审核建议

- `storage`、`archive`、`fastboot` 能力较强，只在用户明确触发的操作中使用。
- 删除、覆盖、`-w`、`erase`、`format`、`flashing unlock` 前必须二次确认。
- 不要静默扫描整机或上传文件；不要绕过权限弹窗。
- 下载后校验 SHA-256 再解压/刷写。
- 展示目标机型与分区，不要一键「盲刷」。
- 对不支持的参数直接报 `UNSUPPORTED_ARG`，不要假装执行。
- 上架官方仓库时，`storage` / `archive` 属于敏感权限，需在描述中说明用途。

---

## 18. 打包、安装与更新

> v0.0.17：插件页安装入口为“插件安装”按钮，向上展开“从本地文件安装”和“从网络直链安装”。直链仅支持 http/https，下载 ZIP 后按普通插件包校验并安装。


### 18.1 打包

```bash
cd com.example.myplugin
zip -r ../com.example.myplugin.zip .
```

- `plugin.json` 位于压缩包根目录；
- 只使用相对路径；
- 命名建议 `<插件ID>.zip`；
- 解压后 ≤ 500 MB、≤ 5000 项。

### 18.2 安装

App → 插件页 → `+` → 选择 ZIP → 校验清单并解压 → 出现在插件列表。

### 18.3 更新

`updateJson` 示例：

```json
{
  "id": "com.example.flashscript",
  "version": "1.0.1",
  "versionCode": 2,
  "download": "https://example.com/com.example.flashscript-1.0.1.zip",
  "changelog": "https://example.com/CHANGELOG.md"
}
```

仅当远端 `versionCode` 大于已安装值时显示更新按钮。

---

## 19. 调试

- 用 `console.log` / `dioxamine.log.*`，Logcat 过滤 `Plugin:<插件ID>`。
- 设置中开启 **WebView 调试**，用 `chrome://inspect` 检查 DOM / 网络 / JS 错误。
- 先用小数据验证流程（如只解压一个 `boot.img`），再处理整包。
- 失败时打印 `archive.list()` 的条目名，确认路径与分区映射。
- 构建时可用 `getHostCapabilities()` 和 `getAppVersionAsync()` 核对宿主能力。

---

## 20. 已知限制与未验证项

- **未在真机 OTG 上实际刷写，也未在真机上实际完成无线调试配对**：
  已有 JVM 单测覆盖参数解析、槽位、vbmeta 改写、无线端口规则和会话状态；
  真机刷写与通知栏配对需按清单验收。
- 无线调试仅支持 Android 11+；系统「使用配对码配对设备」弹窗和配对码由目标机
  生成，**必须保持弹窗打开并在有效期内提交**。离开弹窗、关闭弹窗或超时后
  配对码失效；App 没有 root/无障碍，无法延长期限、读取或重开系统配对弹窗。
- 本机无线调试 API 默认只配对/连接本机（回环地址或 `isSelf` 候选）。
  显式传入其他 `host` 才匹配该主机的 mDNS 候选，且不使用本机的端口兜底。
- 本机自连可能无法通过 mDNS 发现自己广播的配对端口；此时必须由用户在
  通知栏补填系统弹窗显示的配对端口。不会进行全端口扫描。
- **通知栏配对需要 Android 13+ 通知权限**（Android 12 及以下视为已授予）。
  App 不再提供通知栏配对，也不声明 `SYSTEM_ALERT_WINDOW`；Android 11+ 设置页
  会隐藏第三方通知栏，这不是本 App 能解决的权限问题。
- 部分厂商 ROM 可能需要开启原生通知样式或悬浮通知权限；通知栏 RemoteInput
  的样式与可用性以系统实际表现为准。
- `startSession()` 若未获得通知权限会失败；插件应先检查 `status()` 或调用
  `requestPermissions()`，且必须由用户手动确认系统授权。
- `wireless.waitSession()` 超时只停止等待，不会自动取消会话；需要清理时
  显式调用 `cancelSession(sessionId)`。
- 配对码和临时端口只保存在内存会话中，不写入日志、配置或磁盘；
  App 不保证在极端情况下系统日志完全不出现网络/系统事件。
- 配对成功后的首次 ADB 连接可能仍需要目标机确认调试授权（是否弹出授权框
  取决于系统与已有授权状态）。
- `flashall`/`update` 需要显式路径（Android 无 `ANDROID_PRODUCT_OUT` 和当前目录的
  `update.zip`）；不解析 `fastboot-info.txt`，也不做 AOSP 的 optimized super 优化路径。
- `format` 依赖宿主 `PATH` 中的 `mke2fs`/`make_f2fs`，App 未内置；缺失时报
  `FORMAT_UNSUPPORTED`。
- USB 传输：读失败按 AOSP 重试 2 次（间隔 100 ms）并尝试 `CLEAR_FEATURE(ENDPOINT_HALT)`；
  Android 公共 USB API 没有 `USBDEVFS_RESET`，无法做端口复位。
- `--slot=other` 需设备返回 `current-slot` 与 `slot-count`；`--force` 跳过分区大小检查与 fastbootd 门控。
- Fastboot 同时只保持一个活动会话；切换设备会断开旧设备。
- 取消不能回滚已写入设备的一个 USB chunk。
- 不支持 7z、RAR、XZ、加密 ZIP。
- `archive.payloadInspect` / `payloadExtract` 只支持 payload major version 2 的完整
  OTA；增量、`partial_update`、`SOURCE_*` 等不支持的 payload 不能提取。
- `archive.superPack` 只支持 slot `a`、header `10.2`、logical block 4096；
  不生成 slot `b` 数据，也不会删除或修改源镜像。源镜像缺失 `AVBf` 只给 warning。
- `payloadExtract` / `superPack` 的取消是协作式的，在下一个数据块边界生效；
  raw `super.img` 输出需要 `superSize` 字节空间，sparse 输出按需分配。
- 没有原始 TCP/UDP/WebSocket API；本地服务请用
  `adb.forwardAdd` + `http.fetch`。
- `archive.extract` 不创建符号链接/硬链接。
- WebView 禁止远程脚本、图片、`fetch`；所有联网走 Bridge。
- 增强版自 v0.0.14 起使用固定 release 签名；包名与官方版不同，不能覆盖安装，数据不迁移。
- v0.0.13 及更早版本为 debug 签名，首次升级到 v0.0.14 需卸载重装一次；v0.0.31 起沿用同一固定 release 签名；v0.0.36 可从 v0.0.35 正常覆盖升级。
- OEM 对 `Android/data`、`Android/obb` 可能还有额外限制。
- 错误码与能力字段以 `getHostCapabilities()` 与实际运行环境为准。

---

## 附录：最小可用插件模板

`plugin.json`：

```json
{
  "schemaVersion": 1,
  "id": "com.example.fastbootexec",
  "name": "Fastboot 参数执行器",
  "version": "1.0.0",
  "versionCode": 1,
  "entry": "index.html",
  "permissions": {
    "common": ["storage"],
    "fastboot": ["fastboot"]
  }
}
```

`index.html`：

```html
<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
</head>
<body>
  <h1>Fastboot 参数执行器</h1>
  <button id="dry">预览</button>
  <button id="run">执行</button>
  <pre id="out"></pre>
  <script>
    const cmd =
      "fastboot -S 64M flash boot /sdcard/Download/boot.img";
    const out = document.getElementById("out");

    document.getElementById("dry").onclick = async () => {
      const res = await dioxamine.fastboot.exec(cmd, { dryRun: true });
      out.textContent = res.steps.join("\n");
    };

    document.getElementById("run").onclick = async () => {
      try {
        const res = await dioxamine.fastboot.exec(cmd, {
          onOutput: t => { out.textContent += t; },
          onProgress: p => console.log(p.percentage + "%")
        });
        out.textContent += "\nexitCode=" + res.exitCode + "\n" + res.stderr;
      } catch (e) {
        out.textContent += "\n[" + (e.code || "ERROR") + "] " + e.message;
      }
    };
  </script>
</body>
</html>
```
