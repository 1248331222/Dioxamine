# Dioxamine 增强版 v0.0.35 发布说明

- 版本：versionName `0.0.35` · versionCode `10035`
- 变化：新增 DSH 本地 HTTP 桥（回环、token、前台服务、发现文件）、共享 DioxOps 执行层

## v0.0.35 变更

### DSH 桥

- 设置 → 杂项新增「暴露执行接口（DSH 桥）」开关，默认关闭；开启前需授予所有文件访问权限，Android 13+ 需允许通知。
- 开启后启动 `DshBridgeService`（`foregroundServiceType=dataSync`），通知显示 `127.0.0.1:PORT`，设置页同步显示端口。
- 服务仅绑定 `127.0.0.1` 的随机端口；每次启动生成 64 位 hex token，所有 HTTP 请求必须带 `?token=`，不符返回 403。
- 发现文件：`/sdcard/Download/DSH-Go/dioxamine-bridge.json`
  `{"enabled":true,"port":<int>,"token":"<hex>","pid":<int>,"ts":<epochMillis>}`；关闭时写 `{"enabled":false}`。
- HTTP 契约：
  - `GET /ping` → `{"ok":true}`
  - `POST /jobs {op,...}` → `{"jobId":"..."}`
  - `GET /jobs/{id}` → running/progress、done/data 或 error/raw+code
- 支持 op：`getvar`、`flashFile`、`bootFile`、`erase`、`setActiveSlot`、`reboot`、`raw`、`wipe`、`inspect`、`extract`、`readText`、`bootCheck`。
- 作业串行执行，进度实时更新；支持空闲 15/30/60 分钟自动关闭。
- 安全：只绑回环、token 不入日志、默认关闭；服务复用 App 当前 ADB/Fastboot 会话。

### 共享执行层

- 新增 `DioxOps`，把 fastboot/archive/fs/adb bootCheck 从 WebView 桥中抽离为无 UI 的可复用实现。
- `DioxaminePluginBridge` 的常用 fastboot/archive/fs 路径改为调用 `DioxOps`；fastboot 锁改为进程级共享 Mutex，避免插件与 DSH 同时操作同一会话。
- `DshRuntime` 由 `MainActivity` 注册当前 ADB/Fastboot provider，供前台服务读取。

### 已知限制

- DSH 桥依赖 App 进程中的 ADB/Fastboot 会话；Activity 被系统回收后仅返回无设备。
- Android 15+ 的 `dataSync` 前台服务可能受系统时长限制。
- DSH 协议为回环明文 HTTP，未启用 TLS；安全边界为 127.0.0.1 + token。

## 验证

- `assembleDebug` 通过。
- `assembleRelease` 使用固定 release 签名编译并校验证书。
- `testDebugUnitTest` 全量通过。
- 未在真机执行 curl 冒烟（本机 shell 不可用）；需安装后开启开关，从发现文件读取端口/token 后调用 `/ping` 与 `/jobs`。

## 文档

- [v0.0.34 发布说明](README-v0.0.34.md)
- [项目 README](../../README.md)
