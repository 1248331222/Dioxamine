# Dioxamine 增强版 v0.0.36 发布说明

- 版本：versionName `0.0.36` · versionCode `10036`
- 变化：Fastboot 协议与刷写策略进一步对齐 AOSP，修复 `partition-size` 隐式十六进制解析

## v0.0.36 变更

### Fastboot 协议

- 响应读取按 NUL 边界解析：支持一次读取中的多条 `INFO`/`OKAY`/`TEXT`/`DATA` 响应，以及一条响应跨多次读取的分片重组。
- `getvar` 同时接受 `OKAY<value>` 与 `INFO<key>: <value>` 两种返回值；新增 `is-logical`、`is-userspace`、`partition-type`、`partition-size` 查询。
- `--slot` 改为执行时向设备查询：`has-slot:<partition>` 决定是否加槽位后缀，`current-slot` 用于隐式当前槽，`slot-count` 用于 `all` / `other`；支持 `--slot=other` 与 `--set-active=other`。
- `-w` 与 AOSP 一致擦除 `userdata`、`cache`、`metadata`；`-S 0` 等同未指定，使用设备 `max-download-size`。
- 刷写前检查：分区不存在报 `PARTITION_NOT_FOUND`；逻辑分区不在 fastbootd 报 `FASTBOOTD_REQUIRED`；镜像展开大小超过分区且未传 `--force` 报 `IMAGE_TOO_LARGE`。
- **修复 `partition-size` 解析**：按 AOSP `fb_fix_numeric_var()` 处理，无 `0x` 前缀的值按十六进制解析（例如 `4000000` 表示 `0x4000000` = 64 MiB，而不是 4,000,000 字节），修复正常刷入被误判为 `IMAGE_TOO_LARGE` 的问题。
- 任意 `reboot-<target>`（如 `reboot-edl`）可下发。
- 移除 raw 流式采样捷径（`flashRawSplit` / `sampleFillRatio` / `FAST_RAW_FILL_THRESHOLD`）；超过 `max-download-size` 的 raw 镜像按 AOSP `sparse_file_import_auto` + `sparse_file_resparse` 语义转换与分片。
- `FastbootConnection` 支持超时可配置（`FastbootClient.setOperationTimeouts`）。

### 共享操作锁与 UI

- `FastbootViewModel` 改用 `DioxOps.fastbootMutex`，UI、插件桥、DSH 共用进程级锁，避免多入口交错执行 `download → flash`。
- UI 刷写不再传缓存的 `maxDownloadSize`，每次按当前模式查询。
- Fastboot UI 刷写对话框新增槽位、强制跳过大小检查、禁用 verity / 校验开关；刷写中显示取消按钮。
- 插件 / DSH：`flashFile` 新增 `force` 选项；新增错误码 `PARTITION_NOT_FOUND`、`IMAGE_TOO_LARGE`、`FASTBOOTD_REQUIRED`。

### 文档

- 插件开发文档更新至 v0.0.36，并重新生成 APK 内置 HTML / 纯文本。
- 英文 Fastboot API 文档、用户指南、README 与 changelog 同步更新。

## 验证

- `:fastboot-kt:test` 132 个测试通过。
- app fastboot 相关测试 45 个通过。
- `:app:assembleDebug` 通过。
- 未在真机复核：新的 preflight 查询（`partition-type` / `partition-size` / `is-userspace` / `has-slot`）与 raw → sparse 路径需真机验证；`partition-size` 隐式十六进制修复已按 `boot_a` 返回 `4000000` 的场景补充单测。

## 文档

- [v0.0.35 发布说明](README-v0.0.35.md)
- [项目 README](../../README.md)
