# Dioxamine 增强版插件开发文档（v0.0.42 完整版）

适用版本：**Dioxamine 增强版 v0.0.42**

| 项目 | 值 |
| --- | --- |
| 包名 | `io.github.rhythmcache.dioxamine.enhanced` |
| versionName | `0.0.42` |
| versionCode | `10042` |
| 签名 | 固定 release（与官方版签名不同，不能互相覆盖） |
| 权限声明 | 分组仍为 `adb` / `common` / `fastboot`；`common: ["wireless"]` 自 v0.0.8 起可用 |

本文档覆盖插件结构、清单、权限、WebView 沙箱，以及完整的 Bridge API：
`adb`、`fastboot`、`fs`、`archive`、`http`、`tempFile`、UI/主题/语言/日志。

主要版本：v0.0.8 起支持本机无线调试配对与 `common: ["wireless"]`；v0.0.10 起仅通知栏输入配对码，
不再声明 `SYSTEM_ALERT_WINDOW`，`startSession()` 不接受 `mode`，状态统一为
`inputMethod: "notification"`；v0.0.12 新增插件自更新；v0.0.16 优化 Fastboot 大文件与
verity 处理；v0.0.17 新增 payload/super，v0.0.18 新增 `zipPack` 与「创意工坊」；
v0.0.19–0.21 增加 payload/zip 并行；v0.0.22–0.31 涉及插件后台/返回键、界面主题与
`dioxamine.ui`、九头蛇工坊仓库；v0.0.32–0.36 将 Fastboot 协议对齐 AOSP；
v0.0.37 补齐 `flashall`/`update`、boot 重打包、`format` 与 USB 读重试；
v0.0.38 更新内置天树刷机至 0.4.7（versionCode 29）并精简插件桥接与归档重复代码；v0.0.39 按 AOSP 对齐 Fastboot（移除宿主刷写预检、`-w` 对齐 WipeTask、多槽位/`--fs-options`、命令参数要求）；v0.0.40 增加 `fastboot-info.txt` 任务解析、`devices`/`-l`/`-h`/`-v` CLI、`update.zip`/`ANDROID_PRODUCT_OUT` AOSP 默认查找，并补充 AOSP probe 测试；v0.0.41 补齐 `fastboot-info.txt` 细节（`--apply-vbmeta`、`erase` WipeTask）、按 AOSP immediate/queued 对齐 `--set-active` 顺序，补充 boot header v1/v4 与 AOSP 向量对照记录；v0.0.42 将 ADB Shell 改为多窗口管理页，新增本地 PTY Shell、应用内全屏窗口、前台会话服务和本地 shell 的 adb 命令桥。
v0.0.7 的参数化 Fastboot、vbmeta 改写、参数化 `flashFile`/`bootFile`、设备连接管理、
取消/暂存/读取、能力清单、结构化错误全部保留。历史细节见 GitHub Releases。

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

| 项目 | 官方版 | 增强版 v0.0.42 |
| --- | --- | --- |
| 包名 | `io.github.rhythmcache.dioxamine` | `io.github.rhythmcache.dioxamine.enhanced` |
| versionName | 0.0.6 | 0.0.42 |
| versionCode | 10006 | 10042 |
| 签名 | release | release（不同 keystore） |
| 插件数据 | 独立 | 独立，不迁移 |

### 1.2 增强能力

| 能力 | 权限 | 主要 API | 额外条件 |
| --- | --- | --- | --- |
| 真实文件系统读写 | `storage` | `dioxamine.fs.*` | 共享存储需系统「所有文件访问」 |
| 压缩包解压 / 线刷包识别 | `archive` | `dioxamine.archive.*` | 读写共享存储需系统授权 |
| OTA payload 解析/提取、super 打包与 ZIP 打包 | `archive` | `payloadInspect`、`payloadExtract`、`payloadToSuper`、`superPack`、`zipPack`、`cancel` | payload 仅完整 v2；super 仅 slot `a`；共享存储需系统授权 |
| 流式下载 / 二进制响应 | `network` | `http.download()`、`fetch({responseType})` | 写共享存储还需 `storage` |
| 参数化 Fastboot 执行与刷写 | `fastboot`（+ `storage`） | `exec()`、`flashFile(..., options)`、`--disable-verity` 等、`cancel`、`stageFile`、`fetch` | 需 Fastboot 设备；沙盒外路径需存储授权 |
| 设备连接管理 | Fastboot：`fastboot`；ADB：`shell` | `listDevices` / `selectDevice` / `connectTcp` / `disconnect` / `waitForDevice` | 运行页需绑定对应 ViewModel |
| 本机无线调试配对与控制 | `common: ["wireless"]` | `dioxamine.adb.wireless.*`（仅通知栏输入、端口探测、配对、连接、断开） | Android 11+；通知权限；运行页需绑定 ViewModel |
| 宿主能力查询与结构化错误 | 无 | `getHostCapabilities()`、新 API 的 `Error.code` | — |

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

权限放错分组或拼写错误会在安装时报错并给出提示。无线调试需新增 `common: ["wireless"]`；
Fastboot 连接管理沿用 `fastboot`，ADB 连接管理沿用 `shell`。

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
const roots = await dioxamine.fs.roots(); // allFilesAccess：系统级授权状态
if (!roots.allFilesAccess) await dioxamine.fs.requestAccess();
```

`requestAccess()` 在 Android 11+ 打开「所有文件访问」页面，旧版打开应用详情页；
返回后重新调用 `roots()` 确认。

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
| TAR / TAR.GZ / TGZ | `ustar`/校验和，GZIP + TAR | 通用、Google 工厂镜像 |
| TAR.MD5 / GZIP | 文件名 / `1f 8b` | 三星 Odin、`super.img.gz` |

不支持 7z、RAR、加密 ZIP；通用 `extract` 不支持 XZ（payload 内部的 `REPLACE_XZ` 由 8.5 支持）。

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

`extract` 选项：`{ entries?: string[]（精确匹配条目名）, overwrite?: boolean（默认 true）, onProgress?: ({filesDone, bytesOut, currentEntry}) => void }`。

`inspect` 的镜像项：`{ entry, partition, size }`；包型：
`google_factory`、`xiaomi_fastboot`、`mtk_scatter`、`qualcomm_rawprogram`、`odin_tar`、`generic`。

### 8.3 示例

`await dioxamine.archive.inspect("/sdcard/Download/rom.tgz")`；
`await dioxamine.archive.extract("/sdcard/Download/rom.tgz", "/sdcard/Download/rom", { overwrite: true, onProgress: p => console.log(p.filesDone, p.currentEntry) })`。

### 8.4 安全规则

条目名规范化后 canonical 路径必须位于目标目录内（阻止 ZIP-slip）；TAR 符号链接/硬链接跳过；
损坏或截断的包抛错，不要自动继续刷写。

### 8.5 OTA `payload.bin`：`payloadInspect` / `payloadExtract`

`payloadInspect(path, options?)` 与 `payloadExtract(path, destPath, options?)` 原生解析 OTA
`payload.bin`，不依赖外部 `payload-dumper`。`path` 可为 payload.bin 或 ZIP（只识别 ZIP 根目录的
`payload.bin`，不整包解压）。只支持 **major version 2 完整 OTA**：`minor_version == 0`、无
`partial_update`、操作类型受支持；增量/`SOURCE_*` 等 `payloadInspect` 返回 `isFull:false`，
提取抛 `UNSUPPORTED_PAYLOAD`。

支持 `REPLACE`、`REPLACE_BZ`、`REPLACE_XZ`、`ZSTD`、`ZERO`、`DISCARD`；一个 operation 可覆盖多个
`dst_extents`，按 extent 顺序流式解压写入。`data_sha256_hash` 校验压缩数据块，
`new_partition_info.hash` 校验完整分区；`verify:false` 跳过比对（仍在结果返回计算值），但可靠性降低。

`payloadInspect` 返回：`{ source, payloadPath, version: 2, payloadCompression, payloadStored, isFull, blockSize, partitions, warnings }`；
`partitions` 项为 `{ name, size, sha256?, operations, compression }`；
`payloadCompression` 为 `stored`/`deflated`/`other`，`payloadStored: true` 表示可随机访问并行。

`payloadExtract(path, destPath, options?)` 选项：
`{ partitions?: string[]（省略/空数组=全部）, overwrite?: boolean（默认 true）, verify?: boolean（默认 true）, threads?: number（默认 0=自动，最多 4）, taskId?: string, onProgress?: fn（见 8.7） }`。
返回 `{ taskId, destDir, files, bytes, partitions:[{name,path,size,sha256}], skipped, threads, warnings }`。

输出为 `<destPath>/<分区名>.img`；目标目录自动创建，写入 `.part` 临时文件，全部成功后才重命名，
失败或取消会清理；`partitions` 含不存在的分区名抛 `INVALID_ARGUMENT`。并发单位为 operation
（单分区内多个 operation 也可最多 4 线程）；`threads` 为实际使用数。直接 `payload.bin`、
ZIP STORED 与压缩 ZIP entry 都支持并行：压缩 entry 先解压到宿主私有临时目录
（`cacheDir/archive_tmp`，进度阶段 `preparingPayload`），任务结束即删除；空间不足报 `IO_ERROR`。

### 8.6 `super.img` 打包：`superPack`

`dioxamine.archive.superPack(options)` 把逻辑镜像按顺序打包成 Android dynamic partition 的
`super.img`。默认参数针对 pad4.04/turner：`superSize = 0x2C0000000`（11,811,160,064）、metadata
65536 字节 × 3、logical block 4096、header version 10.2。只支持 slot `a`；自动生成
`<name>_a` 与空 `<name>_b` 定义，组为 `default`/`main_a`/`main_b`。

```javascript
const result = await dioxamine.archive.superPack({
  outputPath: "/sdcard/Download/super.img",
  superSize: 0x2C0000000, slot: "a",
  groupMaxA: 0x2C0000000, groupMaxB: 0x2C0000000,
  metadataMaxSize: 65536, metadataSlotCount: 3,
  logicalBlockSize: 4096, headerVersion: "10.2",
  virtualAb: true, sparse: true, verify: true, overwrite: true,
  images: [
    { partition: "system", path: "/sdcard/Download/system.img" },
    { partition: "vendor", path: "/sdcard/Download/vendor.img" }
  ],
  taskId: "pack-super", onProgress: p => {}
});
```

`superSize`、`groupMaxA`、`groupMaxB`、`images` 必填（`groupMax*` 0 表示不限制）；`sparse:false`
输出 superSize 字节 raw；`virtualAb` 写入 VIRTUAL_AB flag。`images` 顺序即布局顺序，每分区按
1 MiB 对齐，首分区位于 metadata 之后的 1 MiB 对齐位置。分区名不能以 `_a`/`_b` 结尾；源镜像须为正数
且 512 字节倍数（非 4K 倍数时 sparse RAW chunk 向上补零，extent 保留精确 512 字节 sector 数）。
打包器生成 2 个 geometry 副本、6 份 metadata（3 主槽 + 3 备份槽）、checksum、分区定义/extent/组/
block device；源镜像末尾非 `AVBf` 时在 `warnings` 提示。返回 `{ taskId, path, size, rawSize, sparse,
chunks, totalBlocks, sha256, partitions:[{name,slot,startSector,sectors,bytes,source}], warnings }`。

`verify:true` 回读输出与源镜像逐字节比对并校验 metadata/sparse 结构；`verify:false` 跳过数据回读，
仍校验结构。`overwrite:false` 且输出已存在抛 `OUTPUT_EXISTS`。源镜像不删除，输出不能与任一输入
相同；写入使用输出目录下 `.part` 临时文件，失败或取消会清理。

### 8.7 长任务进度与取消

`payloadExtract`、`superPack`、`zipPack` 的 `onProgress` 接收
`{ taskId, phase, partition?, entry?, entriesDone?, entriesTotal?, current, total, percent, message }`；
`phase` 为 `checking` / `preparingPayload` / `extracting` / `packing` / `verifying` / `done` / `cancelled`。
宿主经 `window.__dioxamine_archive_task_progress(callbackId, payloadJsonString)` 投递，旧回调
`__dioxamine_archive_progress` 与 `archive.extract` 进度格式不变；约每 200ms 节流，`done`/`cancelled`
与首次 `checking` 强制上报。

`await dioxamine.archive.cancel(taskId?)`：传 `taskId` 取消对应活跃任务，不传/空串取消当前插件
所有活跃 archive 任务，返回 `{ cancelled: true|false }`。取消是协作式的，在下一数据块边界停止，
清理 `.part` 并 reject `CANCELLED`，不留下最终文件。`taskId` 可由调用方指定，否则宿主生成并随
结果返回；同一活跃 `taskId` 重复使用时抛 `INVALID_ARGUMENT`。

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
const result = await dioxamine.archive.zipPack("/sdcard/Download/rom", "/sdcard/Download/rom.zip", {
  entries: ["boot.img", "images/"], // 可选；省略或空数组=递归全部
  compression: "deflate",           // "deflate" | "store" | "auto"；默认 deflate
  level: 1,                         // 默认 1；1–9；仅 deflate 有效
  threads: 0,                       // 默认 0=自动，最多 4 线程
  overwrite: true, taskId: "pack-rom", onProgress: p => {}
});
```

返回 `{ taskId, path, size, entries, bytes, compression, level, storedEntries, deflatedEntries, warnings }`。

- 只用标准 ZIP `store`/`deflate`（不用 zstd），默认 level 1；`auto` 规则见 8.21。
- 多文件 deflate 自动并行（默认最多 4 线程，`threads:1` 强制顺序）；`store` 始终单线程；
  结果返回实际 `threads`。
- 支持 ZIP64、UTF-8 文件名、修改时间、空文件/空目录；符号链接跳过并记入 `warnings`。
- 入口必须是 `sourceDir` 内相对路径，拒绝绝对路径、`..`、越界路径；输出不能位于源目录内。
- 输出先写同目录 `.part` 临时文件，失败或取消会清理；不修改/删除源目录和源文件。
- 复用 `archive` 权限；共享存储路径仍需 `storage`。

进度字段为 `entry`（当前相对路径）、`entriesDone`、`entriesTotal`，其余同 8.7；
取消共用 `archive.cancel(taskId?)` 与 `taskId` 命名空间。错误码：
`INVALID_ARGUMENT`、`FILE_NOT_FOUND`、`OUTPUT_EXISTS`、`PERMISSION_DENIED`、`IO_ERROR`、`CANCELLED`。

### 8.21 `payloadToSuper`、压缩 ZIP payload 与 `zipPack auto`

`dioxamine.archive.payloadToSuper(options)` 把 payload 中的逻辑分区**直接写入 `super.img`**，
不落地中间镜像；相同参数和分区顺序下与“`payloadExtract` → `superPack`”逐字节等价。
物理分区仍按 `payloadExtract` 语义输出到 `destDir`；逻辑/物理分区名不能重叠且必须存在，
`logicalPartitions` 必填且非空，顺序即布局顺序。

```javascript
const result = await dioxamine.archive.payloadToSuper({
  otaPath: "/sdcard/Download/ota.zip",   // 也可直接传 payload.bin；兼容别名 path
  destDir: "/sdcard/Download/out",       // 有物理分区时必填
  outputPath: "/sdcard/Download/super.img",
  superSize: 0x2C0000000, slot: "a",     // slot 仅支持 a
  groupMaxA: 0x2C0000000, groupMaxB: 0x2C0000000,
  metadataMaxSize: 65536, metadataSlotCount: 3,
  logicalBlockSize: 4096, headerVersion: "10.2",
  virtualAb: true, sparse: true, verify: true, overwrite: true,
  logicalPartitions: ["system", "vendor"],  // 必填且非空
  physicalPartitions: ["boot", "vbmeta"],   // 省略=除逻辑分区外全部；[]=不提取
  threads: 0, taskId: "ota-to-super", onProgress: p => {}
});
```

返回 `{ taskId, path, size, rawSize, sparse, chunks, totalBlocks, sha256, physical, partitions, skipped, warnings, threads }`；
`physical` 项为 `{name,path,size,sha256}`，`partitions` 项为
`{name,superName,slot,startSector,sectors,bytes,sha256}`；`overwrite:false` 时已存在的
物理分区记入 `skipped`。哈希校验、`.part` 清理、取消与进度阶段同 8.5–8.7（进度增加
`preparingPayload`）；错误码沿用 8.8 及 `INVALID_ARGUMENT`、`OUTPUT_EXISTS`、`IO_ERROR`、`CANCELLED`。

**压缩 ZIP 内 payload**：`payloadInspect` 返回 `payloadCompression`（`stored`/`deflated`/`other`）
与 `payloadStored`；DEFLATED 或其它压缩 entry 的 `payloadExtract`/`payloadToSuper` 会先解压到
宿主私有临时目录再并行提取，`getHostCapabilities().archive.payloadCompressedZip` 为 `true`。

**`zipPack` 的 `auto` 压缩**：`compression: "auto"` 对 `.img`、`.raw`、`.zip`、`.apk`、`.gz`、
`.xz`、`.zst`、`.bz2`、`.7z`、`.rar`、`.jpg`、`.jpeg`、`.png`、`.webp`、`.mp4`、`.so`、`.dex`、
`.odex`、`.vdex`、`.apex` 使用 store，其余使用 deflate；结果增加 `storedEntries`/`deflatedEntries`，
能力清单 `zipCompression` 增加 `auto`。默认仍为 `deflate` level 1。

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
dioxamine.fastboot.exec(argv: string[] | string, options?: {
  dryRun?: boolean, chunkSize?: number,
  onOutput?: (text: string) => void,
  onProgress?: (p: { current:number, total:number, percentage:number, status:string }) => void
}): Promise<{ exitCode:number, stdout:string, stderr:string, steps:string[], warnings:string[], dryRun?:boolean }>
```

- `argv` 为数组或一行命令；支持单/双引号、反斜杠转义；开头 `fastboot` 可省略。
- `dryRun: true` 仅解析并返回步骤，不连接、不修改设备。
- 设备返回 FAIL 时 `exitCode = 1`，设备消息进 `stderr`，Promise 仍 resolve；
  解析/权限/设备/IO 错误 reject，带稳定 `code`。
- 步骤串行执行并占用宿主 Fastboot 操作互斥锁；`onOutput` 流式接收步骤、INFO 和设备输出，
  `onProgress` 接收刷写/读取进度。用法见 15.1。

#### 支持的 flag（必须写在命令前）

| Flag | 行为 |
| --- | --- |
| `-w` | 按 AOSP `WipeTask` 处理 `userdata`、`cache`、`metadata`：查询 `partition-type` 后 `erase`，再按支持的文件系统尝试 `format`（缺少类型/生成器时跳过格式化）；`--force` 时先按需取消 snapshot |
| `-s <serial>` | 按 id/deviceName/label 选择 Fastboot 设备 |
| `-S <size>` | 分块上限（`64M`/`4M`/`512K`/数字）；`0` 等同未指定，使用设备 `max-download-size`（AOSP `get_sparse_limit()` 语义） |
| `--slot=<字母>` / `all` / `other` | 执行时按设备 `getvar has-slot:<partition>`、`current-slot`、`slot-count` 解析；单字母槽位按 `slot-count` 校验（支持多于 2 槽），`all` 按 `slot-count` 展开，`other` 取当前槽的下一槽；`has-slot` 不支持时视为无槽位；`--slot=all` 时 `has-slot` 查询失败报错（AOSP 语义） |
| `--set-active=<字母>` / `other` | 按 AOSP `FastBootTool::Main()` 顺序：immediate 命令先执行，随后发送 `set_active`，再执行队列任务（`flash`、`reboot`、`-w` wipe）；`other` 在执行时用 `current-slot` + `slot-count` 解析 |
| `-a` | 等价 `--set-active`，槽位取 `--slot` |
| `--disable-verity` | 刷前改写 vbmeta flags bit0 |
| `--disable-verification` | 刷前改写 vbmeta flags bit1 |
| `--force` | 跳过 `android-info.txt` 要求（AOSP `CheckRequirements`）与 `flashall`/`update` 动态分区的 fastbootd 门控（AOSP `FlashTask`）；不改变普通 `flash` 语义 |
| `--skip-reboot` | 不追加 `flashall` / `update` 之后默认的 `reboot system` |
| `--skip-secondary` | 不刷 `*_other.img` 到副槽 |
| `--exclude-dynamic-partitions` | 跳过 `super_empty.img` 中的动态（逻辑）分区镜像 |
| `--disable-fastboot-info` / `--disable-super-optimization` | `flashall`/`update` 默认优先解析 `fastboot-info.txt`，`--disable-fastboot-info` 回退 images 表；`--disable-super-optimization` 接受，当前仍走普通刷写路径（optimized super 未实现） |
| `--fs-options <opts>` | 解析 `casefold`、`projid`、`compress` 并传给 `mke2fs` / `make_f2fs`（AOSP `ParseFsOption`）；无生成器时按 `FORMAT_UNSUPPORTED` |
| `-b <addr>` / `--base <addr>` | boot 镜像基址（十六进制） |
| `-c <cmdline>` / `--cmdline <cmdline>` | boot 镜像命令行 |
| `--kernel-offset` / `--ramdisk-offset` / `--second-offset` / `--tags-offset` / `--dtb-offset` | boot 镜像加载偏移（十六进制） |
| `--page-size <size>` / `--header-version <n>` | header v0-v2 页大小（默认 2048）/ header 版本 0–4 |
| `--os-version <ver>` / `--os-patch-level <YYYY-MM-DD>` | `MAJOR[.MINOR[.PATCH]]` / 安全补丁级别 |
| `--dtb <file>` / `--ramdisk <file>` | DTB（仅 header v2）/ 重打包用 ramdisk |
| `--board <name>` | boot 镜像 board 名（旧版 header） |

不传 `--slot` 时，执行层会按 AOSP 语义对 `has-slot=yes` 的分区自动补 `current-slot` 后缀；`dryRun` 不连接设备，因此 `other` 或隐式当前槽只返回基础分区名。

#### 支持的命令

`flash <partition> <file>`（AOSP 语义：文件名必填）、`erase <partition>`、
`format[:fs[:size]] <partition>`、
`reboot [system|bootloader|recovery|fastboot]`、任意 `reboot-<target>`（如 `reboot-edl`）、`set_active <slot>`、`getvar <name|all>`、`oem <args>`、
`flashing <lock|unlock|lock_critical|unlock_critical|get_unlock_ability>`、
`gsi <args>`、`delete-logical-partition <name>`、
`create-logical-partition <name> <size>`、
`resize-logical-partition <name> <size>`、`update-super <name>[:wipe]`、
`snapshot-update <cancel|merge>`、`fetch <partition> <destPath>`、
`stage <file>`、`boot <kernel> [ramdisk [second]]`（AOSP 语义：kernel 必填）、
`flash:raw <partition> <kernel> [ramdisk [second]]`、
`flashall [directory]`（省略时读 `ANDROID_PRODUCT_OUT`）、`update [zip]`（省略时使用当前目录 `update.zip`）、`continue`、`shutdown`。

#### 明确不支持（报 `UNSUPPORTED_ARG`，错误带名称）

- `devices`（用 `fastboot.listDevices()`）
- PC 专属：`-p`、`-i`、`-n`、`-u`、`--unbuffered`、`--wipe-and-use-fbe`
- `-l devices` / `devices` 已映射到宿主设备列表；`-h` / `help` 返回帮助，`-v` 接受为 verbose 兼容
- 任何未知 option/command

#### 刷写前检查（preflight，AOSP 对齐）

普通 `fastboot flash` 按 AOSP 语义不做宿主侧分区存在性、大小或 fastbootd 预检：直接发送
`download:` 与 `flash:<partition>`，由 bootloader 返回 OKAY/FAIL。`partition_ab` 等 OEM 别名
会原样透传（AOSP `do_for_partition()` 只在 `has-slot:<传入名>` 为 `yes` 时追加槽位）。

`FastbootClient.flash` 仍按 AOSP `do_flash()` 做两项发送前处理：

- `getvar is-logical:<partition>` 为 `yes` 时先发送 `resize-logical-partition` 到展开后的镜像大小；
- raw 非逻辑镜像末尾带 `AVBf` 且 `partition-size` 更大时，把 footer 搬到分区末尾并提升下载大小。

`--force` 用于跳过 `android-info.txt` 要求与 `flashall`/`update` 动态分区的 fastbootd 门控。

#### `--disable-verity` / `--disable-verification` 的真实行为

1. 文件头 `AVB0` → 独立 vbmeta；`ANDROID!` → boot 类镜像，若末尾 64 字节是 `AVBf`
   footer，读取 `vbmeta_offset`/`vbmeta_size` 定位内嵌 vbmeta。
2. 修改 vbmeta 头 offset 120 的 32 位 flags 低字节：bit0=disable-verity，
   bit1=disable-verification；只对低字节按位 OR，保留已有其它 flags 位。
3. 只在发送过程中替换这几个字节，不复制整份镜像到缓存、不修改源文件。
4. 严格按 AOSP `EndsWith` 规则：仅分区名以 `vbmeta`、`vbmeta_a`、`vbmeta_b`
   结尾才改写（如 `vbmeta`、`guest_vbmeta_b`；`vbmeta_system` 不匹配）。
   设备没有 vbmeta 分区时才回退改写 `boot`/`boot_a`/`boot_b` 的内嵌 vbmeta。
   其它分区带这两个参数会忽略并按原文件刷写，并通过 `warnings`/`stderr` 说明。

#### boot 镜像重打包（`boot` / `flash:raw` / `bootFile`）

`boot KERNEL [RAMDISK [SECOND]]` 与 `flash:raw PARTITION KERNEL [RAMDISK [SECOND]]`
按 AOSP `LoadBootableImage()` 处理：

- `KERNEL` 以 `ANDROID!` 开头时视为已是 boot 镜像：原样使用，`--cmdline`/`-c` 原地改写
  header（v0-v2 偏移 64，v3+ 偏移 44）；同时给 ramdisk 报 `BOOT_IMAGE_INVALID`。
- 否则按 `mkbootimg` 语义生成 header v0-v4，默认值与 AOSP fastboot 一致：base
  `0x10000000`、kernel offset `0x8000`、ramdisk offset `0x01000000`、second offset
  `0x00f00000`、tags offset `0x100`、dtb offset `0x01100000`、page size 2048。
- v0-v2 按页对齐，`id[]` 全零（同 `bootimg_utils.cpp`）；v3/v4 固定 4096 页，不允许
  second/dtb；`--dtb` 仅 v2。生成的镜像写到缓存临时文件，刷写/启动后删除。
  `flash:raw` 忽略 `--disable-verity`/`--disable-verification` 并警告（AOSP 原样刷入）。

#### 更新包（`flashall` / `update <zip>`）

- `update <zip>` 打开 zip；`flashall <directory>` 读取本地目录（没有 `ANDROID_PRODUCT_OUT`，
  两者都必须显式给路径）。
- 必须有 `android-info.txt`，按 AOSP `CheckRequirements()` 校验（`require`/`reject`、
  `require-for-product`、`product`/`board` 别名、`|` 多选、末尾 `*` 前缀匹配、
  `partition-exists`）。不满足且未传 `--force` 报 `ANDROID_INFO_MISMATCH`；
  `partition-exists` 强制对应镜像必选，未知分区名报错。
- 镜像顺序遵循 AOSP `images` 表：boot-critical 分区 → 存在 `super_empty.img` 时执行
  `update-super` → 普通 OS 分区。`*_other.img` 未传 `--skip-secondary` 时刷到副槽；
  `bootloader.img`、`cache.img`、`radio.img`、`super.img`、`userdata.img`
  （`ImageType::Extra`）不参与 `flashall`/`update`。
- 通过 `super_empty.img` 的 liblp metadata 判断动态分区：设备不在 fastbootd 时先重启进入
  并等待重连（除非 `--force`），每个动态分区首次刷写前 resize 到 0（AOSP `AddResizeTasks`）。
- 设备支持 A/B 时先 `set_active`；`snapshot-update-status` 非 `none` 时先取消快照。
  `--skip-reboot` 抑制末尾默认的 `reboot system`。

#### `format[:fs[:size]] <partition>`

按 AOSP `fb_perform_format()`：

- 查询 `partition-type:<partition>` 与 `partition-size:<partition>`，可覆盖
  `fs` 与 `size`（与设备不一致时警告）。
- 只支持 `ext4` 与 `f2fs`，其它类型报 `FORMAT_UNSUPPORTED`。
- 从 `PATH` 查找 `mke2fs` / `make_f2fs`（参数与 AOSP `fs.cpp` 一致，包括
  `erase-block-size` / `logical-block-size` 的 stride 计算）生成镜像后刷入。
  App 不内置这两个程序；找不到时报 `FORMAT_UNSUPPORTED`，不会假装已格式化或降级为 erase。

### 10.3 参数化 flashFile / bootFile

`fastboot.flashFile(partition, path, onProgress, options?)` 的 `options`：
`{ maxChunkSize?: number|string（字节或 "64M"/"4M"/"512K"）, prefixParams?: string|string[]（与 exec 共用解析）, disableVerity?: boolean, disableVerification?: boolean, slot?: "a"|"b"|"all"|"other", serial?: string, force?: boolean }`。
未知键报 `UNSUPPORTED_ARG`；`maxChunkSize` 透传到分块上限；`serial` 选择设备；`slot` 的
`other`/隐式当前槽在执行时由设备解析；`force` 跳过刷前大小检查；大镜像按路径分块读取，不进 JS。

`fastboot.bootFile(path, onProgress, options?)` 的 `options`：
`{ base?: string, cmdline?: string, dtb?: string, ramdisk?: string, serial?: string }`。
`base`/`cmdline`/`dtb`/`ramdisk` 使用与 `boot`/`flash:raw` 相同的重打包逻辑；
`getHostCapabilities().fastboot.bootOptions` 为 `true`。

### 10.4 取消

`fastboot.cancel()`

- 取消 `exec`、`flashFile`、`bootFile`、`stageFile`、`fetch`；在分块/命令间检查取消，
  等待写盘时取消会中断当前 USB 连接。
- 已写入的单个 USB chunk 无法回滚，设备通常需重新连接；当前调用 reject（`code = "CANCELLED"`），
  操作结束后取消标志清除。

### 10.5 暂存与读取

- `fastboot.stageFile(path, onProgress)` → `{ success, bytesTransferred }`，不经过 Base64。
- `fastboot.fetch(partition, destPath?, onProgress)` → `{ success, path, bytes }`；省略
  `destPath` 时写到 App 缓存并返回路径，写共享存储需 `storage` 与系统授权。按 AOSP 规则先查询
  `max-fetch-size` 与 `partition-size`，再循环 `fetch:<partition>:<offset>:<size>` 直到完成；
  设备未报告 `max-fetch-size` 时明确返回不支持。

### 10.6 设备连接管理

```javascript
await dioxamine.fastboot.listDevices();
await dioxamine.fastboot.selectDevice(id);
await dioxamine.fastboot.connectTcp(host, port?); // 默认 5554
await dioxamine.fastboot.disconnect(id?);
await dioxamine.fastboot.waitForDevice(30000, target?);
```

- `listDevices()` 返回 `{ supported, activeDeviceId, devices:[{id,serial,label,deviceName,transport,mode,state,connected,maxDownloadSize}] }`；
  `selectDevice(id)` 按 id/deviceName/label 匹配；`disconnect` 不传 id 关闭当前会话，传 id 断开指定设备；
  `waitForDevice` 超时 reject `TIMEOUT`。
- **限制**：同时只维护一个活动会话；切换设备会关闭旧会话，新设备未连接时后续刷写报 `NO_DEVICE`。
- 运行页未绑定 Fastboot 控制时返回 `{ supported:false, reason }`，能力清单对应字段为 `false`。

### 10.7 宿主能力清单

`await dioxamine.getHostCapabilities()`：

```json
{
  "appVersionCode": 10042, "appVersionName": "0.0.42",
  "applicationId": "io.github.rhythmcache.dioxamine.enhanced",
  "fastboot": {
    "exec": true, "flashOptions": true, "bootOptions": true,
    "flashRaw": true, "updatePackages": true, "format": true,
    "listDevices": true, "selectDevice": true, "connectTcp": true,
    "disconnect": true, "waitForDevice": true, "cancel": true,
    "stageFile": true, "fetch": true, "verityRewrite": true,
    "supportedCommands": ["..."], "supportedFlags": ["..."]
  },
  "adb": { "listDevices": true, "selectDevice": true, "connectTcp": true,
           "disconnect": true, "waitForDevice": true },
  "archive": {
    "payloadInspect": true, "payloadExtract": true, "payloadToSuper": true,
    "payloadCompressedZip": true, "superPack": true, "cancel": true,
    "zipPack": true, "payloadCompression": ["none", "bzip2", "xz", "zstd"],
    "superSparse": true, "zipCompression": ["store", "deflate", "auto"],
    "zipLevels": [1,2,3,4,5,6,7,8,9], "zipDefaultLevel": 1,
    "zipThreads": 4, "payloadThreads": 4
  },
  "wireless": {
    "pairing": true, "pairingSession": true, "notificationInput": true,
    "discoverPairing": true, "selfConnect": true,
    "openSettings": true, "requestPermissions": true
  }
}
```

请优先用方法存在性和该能力对象做降级；连接控制字段可能因运行页绑定情况为 `false`。

---

## 11. ADB API

**权限**：按方法分别需要 `shell` / `push` / `pull` / `install` / `forward` / `reverse`；
原有 ADB 连接管理需 `shell`。`dioxamine.adb.wireless` 需 `common: ["wireless"]`，不需要 `shell`（见 11.4）。

### 11.1 基础方法

```javascript
await dioxamine.adb.getActiveDevice();
// { connected:true, id, label, model, androidVersion, apiLevel, uniqueId, isRoot,
//   transport, mode, supportsShellV2 } 或 null
await dioxamine.adb.shellExec("getprop ro.product.model"); // { exitCode, stdout, stderr }
const session = await dioxamine.adb.openInteractiveShell();
// { sessionId, onData(fn), onClose(fn), write(base64), resize(cols, rows), close() }
await session.write(dioxamine.utf8ToBase64("ls\n"));
```

`pull(remotePath, requestId)` → `{ bytesTransferred }`；`push(localRequestId, remotePath)` →
`{ bytesTransferred }`；`forwardAdd(local, remote)` / `reverseAdd(remote, local)`；
`forwardRemove(local)` / `reverseRemove(remote)`。`requestId` 来自 `requestFilePicker`。

### 11.2 连接管理

```javascript
await dioxamine.adb.listDevices();
// { supported, activeDeviceId, devices:[{id,serial,label,deviceName,transport,mode,state,model?,androidVersion?,apiLevel?}] }
await dioxamine.adb.selectDevice(id);
await dioxamine.adb.connectTcp(host, port?); // 默认 5555
await dioxamine.adb.disconnect(id?);
await dioxamine.adb.waitForDevice(30000, target?);
```

ADB 支持多设备并存，`selectDevice` 只切换 active client；未绑定 ADB 控制时返回
`{ supported:false, reason }`；`waitForDevice` 超时 reject `TIMEOUT`。

### 11.3 端口转发示例

```javascript
await dioxamine.adb.forwardAdd("tcp:8080", "tcp:8080");
const res = await dioxamine.http.fetch("http://127.0.0.1:8080/status");
```

插件会话结束时端口映射自动清理。

### 11.4 本机无线调试：`dioxamine.adb.wireless`

**权限**：`common: ["wireless"]`（不需要 `shell`）。仅通知栏输入：v0.0.10 起不再创建悬浮窗、
不声明/申请 `SYSTEM_ALERT_WINDOW`。适用 Android 11（API 30）及以上，基于系统无线调试的 TLS
配对协议（SPAKE2 + TLS），与手动配对共用 App 的 ADB 密钥。配对码和端口由系统
「设置 → 开发者选项 → 无线调试 → 使用配对码配对设备」临时生成，**弹窗必须保持打开并在
超时前提交配对码**；普通 App 无法读取、延长或重开该弹窗。配对码只用于本次内存会话，不写日志、不落盘。

```javascript
const w = dioxamine.adb.wireless;
if (w && typeof w.startSession === "function") { /* 可用 */ }
const caps = await dioxamine.getHostCapabilities();
if (caps.wireless && caps.wireless.pairingSession) { /* 可用 */ }
```

#### 11.4.1 `status()`

```javascript
await dioxamine.adb.wireless.status();
// { supported:true, notificationPermission:true, wifiIp?, localhostConnected:false,
//   connectPort?, pairingPort?, sessionActive:true, sessionId? }
```

- `notificationPermission` 为 Android 13+ 通知权限，Android 12 及以下视为已授予。
- `connectPort` 可来自活跃会话或本机探测（`service.adb.tls.port`、`service.adb.tcp.port`、5555、5557–5585）。
- `pairingPort` 仅在活跃会话中探测到时有值，不会永久保存。同一时间只有一个会话，新会话取消旧会话。

#### 11.4.2 `discoverPorts(options?)` / `discoverPairing(options?)`

```javascript
await dioxamine.adb.wireless.discoverPorts({ timeoutMs: 3000, includeConnect: true });
// { candidates:[{host,port,serviceName,serviceType,deviceId,isSelf}],
//   connectCandidates:[...], pairingPort?, connectPort? }
```

- `timeoutMs` 为 500–15000（默认 3000）；`includeConnect:false` 只扫描配对服务。
- `candidates` 仅含 `_adb-tls-pairing._tcp`；`connectCandidates` 含 `_adb-tls-connect._tcp`
  与本机 TCP 探测结果。`isSelf:true` 才可用于本机自连。`discoverPairing(options?)` 等同于
  `discoverPorts({...options, includeConnect:false})`。只做 mDNS 与已发现端口探测，不做全端口扫描；
  个别 ROM 发现不到自身广播时需在通知栏手动输入端口。

#### 11.4.3 通知栏交互式配对

```javascript
await dioxamine.adb.wireless.requestPermissions({ notification: true, timeoutMs: 60000 });
const started = await dioxamine.adb.wireless.startSession({
  port: 0, autoConnect: true, timeoutMs: 120000   // 0/省略=自动探测；10s–600s，默认 120s
});
// { sessionId:"pair_...", inputMethod:"notification", status:"waiting" }
await dioxamine.adb.wireless.openSettings();
const result = await dioxamine.adb.wireless.waitSession(started.sessionId, { timeoutMs: 120000 });
// { success:true, sessionId, host?, requestedHost?, port, connectPort,
//   connectHost, deviceId, codeReceived:true, connected, autoConnectRequested }
```

- `startSession()` **没有 `mode` 参数**；无通知权限时 reject `PERMISSION_DENIED`。
- 通知栏在会话 `waiting` 时显示「输入配对码」，端口未探测到时另显示「输入配对端口」；
  开始配对后输入动作消失。配对码合法不代表正确。
- `waitSession()` 超时只停止等待，不取消会话；需要时调用 `cancelSession(sessionId)`。
- 插件自定义输入：`submitCode(sessionId, "123456", 41235?)` → `{accepted:true, sessionId}`；
  `submitPort(41235)` → `{accepted:true, sessionId, port}`。格式错误 reject `INVALID_ARGUMENT`；
  配对码已接受但端口未知时会话保持 `waiting`，后续 mDNS/通知栏/`submitPort` 可继续。

```javascript
await dioxamine.adb.wireless.getSession(started.sessionId);
// { sessionId, inputMethod, status, host, requestedHost, pairingPort?, connectPort,
//   connectHost, pairingCandidates, connectCandidates, message, errorCode, deviceId,
//   isSelf, autoConnect, codeReceived, active, createdAt, finishedAt }
// status: waiting / pairing / success / failed / cancelled
await dioxamine.adb.wireless.cancelSession(started.sessionId); // { cancelled:true }，无匹配也不报错
```

`getSession(sessionId?)` 省略/空串返回当前会话，ID 不匹配返回 `null`。`waitSession`：
`success` resolve；`failed` reject（`error.code` 为会话错误码）；`cancelled` reject `CANCELLED`；
超时 reject `TIMEOUT` 但不取消会话。`connected` 仅表示返回时是否观察到 ADB 连接，
`autoConnect:true` 时连接仍可能进行中，可稍后 `connect()` 或等待设备列表出现。

#### 11.4.4 直接配对：`pair(options)`

```javascript
const paired = await dioxamine.adb.wireless.pair({
  host: "127.0.0.1", port: 41235, code: "123456", timeoutMs: 15000
});
// { success:true, host, port, deviceId }
```

`host` 默认 `127.0.0.1`；`port`（系统弹窗显示）和 6 位数字 `code` 必填；`timeoutMs` 1s–60s（默认 15s）。
`pair()` 不探测端口、不自动连接；成功后需调用 `connect()`。

#### 11.4.5 连接与断开

```javascript
await dioxamine.adb.wireless.connect({ host: "127.0.0.1", port: 0, timeoutMs: 30000 });
// { success:true, host, port, deviceId }；host 省略=本机，port 0/省略=status 的 connectPort
await dioxamine.adb.wireless.disconnect(id?); // 返回 { disconnected:"..." }，未找到为空串
```

- `connect()` 只匹配目标 host:port，等待其出现在已连接设备列表；`timeoutMs` 0.5s–60s（默认 30s），超时 `TIMEOUT`。
- `connect()` 不改变 `activeDeviceId`；切换设备用 `dioxamine.adb.selectDevice(id)`（需 `shell`）。
- `disconnect()` 不传 id 时只查找并断开本机条目。

#### 11.4.6 设置与权限

```javascript
await dioxamine.adb.wireless.openSettings();   // { opened:true }，失败回退系统设置
await dioxamine.adb.wireless.requestPermissions({ notification: true, timeoutMs: 60000 });
// { notificationPermission:true }（超时另含 timedOut:true）
```

`openSettings()` 只打开开发者选项，配对弹窗需用户手动点击；`requestPermissions()` 只处理通知权限，
不支持/不要传 `overlay`；`pair()` 只需插件已获 `wireless` 权限。

#### 11.4.7 自连与连接其他设备

| 场景 | host | 端口规则 |
| --- | --- | --- |
| 本机自连 | 省略、`127.0.0.1`、`localhost`、`::1` | 只接受 `isSelf:true` 候选；连接端口可回退本机探测 |
| 其他手机 | 显式非回环 host | 只匹配该 host 的 mDNS，**不使用**本机探测端口 |
| 显式端口 | `port > 0` | 优先于自动探测，但仍须匹配所选 host |

原有二维码配对、手动配对码流程不变，不使用本 API。

#### 11.4.8 错误码

`wireless.*` reject 统一为 `error.code` / `error.message`：

| code | 含义 |
| --- | --- |
| `PERMISSION_DENIED` | 未声明/被拒绝 `wireless`，或缺少通知权限 |
| `INVALID_ARGUMENT` | 主机、端口或 6 位配对码格式错误，或未探测到配对端口 |
| `UNSUPPORTED_ARG` | 宿主未绑定无线控制，或请求已移除的悬浮窗输入 |
| `TIMEOUT` | 等待配对/连接/权限授权超时 |
| `CANCELLED` | 会话被取消 |
| `PAIR_CODE_REJECTED` | 设备拒绝配对码（错误或已失效） |
| `PORT_CLOSED` | 配对端口未监听，通常是系统配对弹窗已关闭 |
| `PAIR_FAILED` | 其他配对失败（协议/TLS/PeerInfo 交换） |

`waitSession` 超时不等于取消会话；`cancelSession` 不会回滚已写入设备的 ADB 授权结果。

#### 11.4.9 安全建议

- 只在用户明确点击「本机无线调试配对」时启动会话，不自动弹通知或请求权限。
- 不持久化配对码、不打印日志、不发送网络或写文件。
- 默认只连本机；显式连接其他 host 时请让用户确认。
- 遇到 `PORT_CLOSED` / `PAIR_CODE_REJECTED` 提示用户重新打开系统配对弹窗获取新码和端口；
  调用前用 `status().supported` 与 `getHostCapabilities().wireless.*` 做能力探测。

### 11.5 插件自更新：`dioxamine.plugin`

**权限**：`common: ["network"]`。只允许当前插件更新自己。更新源支持 `http://`、`https://`、
`file://`、`content://` 和绝对本机路径；不传 `source` 时使用当前 `plugin.json` 的 `updateJson`。

```javascript
await dioxamine.plugin.getInfo(); // { id, name, version, versionCode, hasUpdateJson, updateJson? }
await dioxamine.plugin.checkUpdate({ source? });
// { available:true, currentVersion, currentVersionCode, latest:{id,version,versionCode,download,changelog?,sha256?} }
// 或 { available:false, currentVersion, currentVersionCode }
await dioxamine.plugin.installUpdate({ source?, onProgress });
// { updated:true, version:"0.4.7", versionCode:29, restartRequired:true }
await dioxamine.plugin.cancelUpdate(); // { cancelled:true|false }
```

`installUpdate` 流程：读取更新 JSON（要求 `id` 一致且 `versionCode` 更高）→ 下载 zip 并按需校验
`sha256` → 读取 zip 根目录 `plugin.json` 再次校验 id/versionCode → **宿主弹出确认框**（当前版本、
新版本、下载地址、新增权限；取消则 reject `CANCELLED`）→ 复用 `PluginInstaller` 安装（路径穿越、
500 MB/5000 条目限制、失败回退旧版本）→ 提示并退出插件页，`restartRequired:true`，重新打开加载新版。
进度 `phase`：`checking`、`downloading`、`verifying`、`confirming`、`installing`；`current`/`total`
为下载字节数（未知为 `-1`）。

**更新 JSON**：`{ id, version, versionCode, download, sha256?, changelog? }`。`download` 可为绝对
http/https/file/content 地址、绝对本机路径，或相对更新 JSON 的路径（基于更新源解析）；
`changelog` 仅返回 http/https 链接。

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

`exitPlugin()` 立即销毁该插件的 WebView 与会话；系统返回键第一次弹出「离开插件」对话框
（后台运行 / 退出插件 / 取消），取消则留在插件页并把返回事件转给插件（网页有历史先后退）。
前台插件以不透明 surface 整屏覆盖；后台插件零尺寸、INVISIBLE、清焦点，WebView/JS/桥接会话
保留，切 tab 不销毁。多个插件可同时后台运行，工坊顶部逐个列出；同一时间只有一个前台插件。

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
`onBackButton(null)` / `onVolumeButton(null)` 关闭拦截。需要自定义返回逻辑时使用
`onBackButton` / `interceptBackButton`；宿主返回键行为见 13.1。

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

`dioxamine.ui` 让插件**按需**使用与应用一致的外观：不调用时不加载样式表；加载后使用应用
`--dioxamine-*` 颜色变量，跟随深浅色、强调色与动态取色。真正的“液态玻璃”无法在插件网页内
实现，插件得到同色系磨砂样式；应用开启液态玻璃时，插件**自身页面**额外使用背景模糊。

```javascript
const theme = dioxamine.ui.getTheme();
// { isDark, liquidGlass, colors:{accent, onAccent, background, text, surface,
//   surfaceVariant, cardBackground, outline, error, ...} }（CSS 字符串）

// kind: 'card' | 'button' | 'tabbar' | 'switch'
dioxamine.ui.apply(el, 'card');
dioxamine.ui.apply(btn, 'button', { variant: 'filled' }); // 'tonal' | 'glass'
dioxamine.ui.apply(sw, 'switch', { checked: true, onChange: on => save(on) });
const tabs = dioxamine.ui.apply(nav, 'tabbar', { index: 0, onSelect: i => showPage(i) });
tabs.setIndex(2); tabs.destroy(); // setIndex 不触发 onSelect

const bar = dioxamine.ui.createTabBar({
  tabs: [{ id: 'home', label: '首页', icon: '<svg …></svg>' }, { id: 'tools', label: '工具' }],
  index: 0, onSelect: id => showPage(id)
});
document.body.appendChild(bar.element);
const css = dioxamine.ui.stylesheet();
dioxamine.onThemeChange(() => { const t = dioxamine.ui.getTheme(); /* 更新界面 */ });
```

`createTabBar` 返回 `{ element, setIndex, getIndex, destroy }`。限制：`apply(el, 'tabbar')` 要求
标签是 `el` 的直接子元素；背景模糊依赖 WebView 的 `backdrop-filter` 与 `color-mix()`，不支持时
退化为不透明底色；液态玻璃关闭或 Android 12 以下时 `liquidGlass:false`，不使用背景模糊。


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
| `FASTBOOTD_REQUIRED` | `flashall`/`update` 中动态分区当前不在 fastbootd，且未使用 `--force` |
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
  { dryRun: true });
console.log(plan.steps, plan.warnings);
const res = await dioxamine.fastboot.exec(
  ["--slot=a", "flash", "boot", "/sdcard/Download/boot.img"], { onOutput: console.log });
if (res.exitCode !== 0) console.error(res.stderr);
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

原生单次调用上限：读文件 16 MB、写文件 32 MB、`fsReadText` 4 MB；超过请用分块 API。

Fastboot 大文件与协议（对齐 AOSP）：

- USB 写入按 16 KiB 起步、成功后放大到 64/256 KiB，失败减半回退；刷写/擦除等待用长超时，
  `fastboot.cancel()` 可中断（连接需重连）。
- 响应按 NUL 边界解析，支持一次读取含多条 `INFO`/`OKAY` 及一条响应跨多次读取；
  `getvar` 同时接受 `OKAY<value>` 与 `INFO<key>: <value>`。
- 设备未报告 `max-download-size` 时直接发送原镜像，不设 256 MiB 回退；超过限制的 raw 镜像
  先按 libsparse 规则转 sparse，再按 `sparse_file_resparse`（含 7/8 满片边界）分片，进度
  total 为实际发送的 sparse 字节数。
- 逻辑分区下载前按展开 `image_size` 发送一次 `resize-logical-partition`。
- raw 非逻辑分区末尾 64 字节为 `AVBf` 且分区更大时，把 footer 搬到分区末尾并把下载大小
  改为分区大小；sparse、逻辑分区、需分片的镜像跳过。
- `--disable-verity`/`--disable-verification` 仅作用于 vbmeta 类分区（必要时 `boot` 回退），
  不复制整份镜像。UI、插件桥与 DSH 共用进程级 fastboot 操作锁，避免交错执行 `download → flash`。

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

- **真机未验证**：尚未在真机 OTG 上完整刷写，也未在真机完成无线配对；JVM 单测覆盖参数解析、
  槽位、vbmeta、无线端口规则与会话状态。`flashall`/`update` 的 fastbootd 重连、`super_empty.img`
  动态分区、`flash:raw`/`boot` 重打包与 `format` 生成器路径需真机验收。
- **无线调试**：仅 Android 11+；系统配对弹窗/配对码必须保持打开并在有效期内提交，App 无 root/
  无障碍，不能延长或重开弹窗。默认只连本机（回环或 `isSelf` 候选），显式传入其他 `host` 才匹配其
  mDNS 且不使用本机端口兜底；mDNS 可能发现不到自身广播，需在通知栏补填端口，不做全端口扫描。
- **通知栏配对**：Android 13+ 需通知权限；部分 ROM 需开启原生通知样式/悬浮通知，RemoteInput
  样式以系统表现为准。`startSession()` 无权限会失败，应先检查 `status()` 或 `requestPermissions()`；
  `waitSession()` 超时需显式 `cancelSession()`。配对码与临时端口只存在内存会话；配对后首次 ADB
  连接可能仍需目标机确认调试授权。
- **Fastboot 行为**：`flashall`/`update` 必须显式给目录/zip 路径（无 `ANDROID_PRODUCT_OUT` 和当前目录
  `update.zip`）；不解析 `fastboot-info.txt`，不走 optimized super 路径。`format` 依赖宿主 `PATH`
  的 `mke2fs`/`make_f2fs`，缺失报 `FORMAT_UNSUPPORTED`。USB 读失败按 AOSP 重试 2 次（100 ms）并
  尝试 `CLEAR_FEATURE(ENDPOINT_HALT)`；Android 公共 USB API 无 `USBDEVFS_RESET`。`--slot=other`
  需设备返回 `current-slot`/`slot-count`。同时只保持
  一个活动会话，切换设备会断开旧设备；取消不能回滚已写入设备的一个 USB chunk。
- **Archive**：不支持 7z、RAR、XZ、加密 ZIP，`extract` 不创建符号链接/硬链接；payload 仅支持
  major version 2 完整 OTA（增量、`partial_update`、`SOURCE_*` 不支持）；`superPack` 仅 slot `a`、
  header `10.2`、logical block 4096，不生成 slot `b` 数据，不删除/修改源镜像，缺 `AVBf` 仅 warning。
  `payloadExtract`/`superPack` 取消是协作式的，在下一数据块边界生效；raw `super.img` 需 `superSize`
  字节空间，sparse 按需分配。
- **其他**：无原始 TCP/UDP/WebSocket API（本地服务用 `adb.forwardAdd` + `http.fetch`）；WebView 禁止
  远程脚本、图片、`fetch`，联网走 Bridge；自 v0.0.14 起固定 release 签名，包名与官方版不同，
  不能覆盖安装，数据不迁移（v0.0.13 及更早已是 debug 签名，首次升级需卸载重装）；OEM 可能额外限制
  `Android/data`/`Android/obb`；错误码与能力字段以 `getHostCapabilities()` 和实际运行环境为准。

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
<!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1"></head>
<body><h1>Fastboot 参数执行器</h1>
<button id="dry">预览</button><button id="run">执行</button><pre id="out"></pre>
<script>
const cmd = "fastboot -S 64M flash boot /sdcard/Download/boot.img";
const out = document.getElementById("out");
document.getElementById("dry").onclick = async () => {
  const r = await dioxamine.fastboot.exec(cmd, { dryRun: true });
  out.textContent = r.steps.join("\n");
};
document.getElementById("run").onclick = async () => {
  try {
    const r = await dioxamine.fastboot.exec(cmd, { onOutput: t => out.textContent += t });
    out.textContent += "\nexitCode=" + r.exitCode + "\n" + r.stderr;
  } catch (e) { out.textContent += "\n[" + (e.code || "ERROR") + "] " + e.message; }
};
</script></body></html>
```
