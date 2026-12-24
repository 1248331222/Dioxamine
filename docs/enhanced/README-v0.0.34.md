# Dioxamine 增强版 v0.0.34 发布说明

- 版本：versionName `0.0.34` · versionCode `10034`
- 变化：工坊已安装插件更新提示、`payloadToSuper` 直写 super、压缩 ZIP payload 并行、`zipPack auto`

## v0.0.34 变更

### 创意工坊更新提示

- 已安装插件现在会对比九头蛇工坊和原版仓库索引（`plugin_feed_cache_hydra.json` / `plugin_feed_cache.json`）；仓库 `versionCode` 高于已安装版本时在已安装卡片显示更新行。多个来源都有更新时取最高 `versionCode`，平手优先九头蛇工坊。
- 底部“创意工坊”tab 增加可更新数量角标（普通底栏与液态玻璃底栏均支持，超过 99 显示 `99+`）。
- 进入工坊时自动检查：缓存为空或超过 30 分钟时后台刷新两个仓库索引，失败保留缓存结果；浏览页手动刷新后也会重算更新提示。
- 更新安装（已安装卡片与浏览页）下载后会读取更新包 `plugin.json`，如相对当前版本新增权限，先弹出确认弹窗列出新增权限；取消返回 `PermissionDenied`，不会安装。

### 宿主性能优化

- **`archive.payloadToSuper(options)`**：把 payload 逻辑分区直接流式写入 `super.img` 对应位置，不再创建逻辑分区中间 `.img`；物理分区仍按 `payloadExtract` 语义输出到 `destDir`；相同参数下 `super.img` 与“`payloadExtract` → `superPack`”逐字节一致。支持 sparse/raw、`verify`、`threads 0–4`、协作式取消、`.part` 清理；返回 `physical`、`partitions`、`skipped`、`threads`、`sha256` 等字段。
- **ZIP 内压缩 payload 并行**：DEFLATED 等压缩 `payload.bin` 先流式解压到 `cacheDir/archive_tmp`（进度阶段 `preparingPayload`），再复用随机访问并行提取器，任务结束删除临时文件；`payloadInspect` 返回 `payloadCompression` / `payloadStored`。
- **`zipPack compression: "auto"`**：`.img` 等疑似不可压缩扩展名使用 store，其余使用 deflate；默认仍为 `deflate` level 1；结果返回 `storedEntries` / `deflatedEntries`。
- **能力声明**：`getHostCapabilities().archive` 增加 `payloadToSuper: true`、`payloadCompressedZip: true`，`zipCompression` 增加 `auto`。
- **进度节流**：沿用既有 200ms 节流与 `done`/`cancelled` 强制上报；新增 `preparingPayload` 阶段。
- **哈希流水线**：沿用 v0.0.33 的并行分区校验；`payloadToSuper` 的分区哈希并行读回，`verify: true` 同时执行 metadata/sparse 结构校验，operation 级哈希仍边读边算。
- **文档与桥接**：`dioxamine-bridge.js` 新增 `dioxamine.archive.payloadToSuper`；插件开发文档更新至 v0.0.34，已重新生成 APK 内置 HTML/纯文本。

### 其他

- 内置插件更新为天树刷机 v0.4.3（versionCode 25）。
- 插件开发文档更新至 v0.0.34，补充 `payloadToSuper`、压缩 payload、`zipPack auto` 与工坊更新提示说明，并重新生成工坊页内置 HTML/纯文本。

### 兼容性

- 现有 `payloadInspect`、`payloadExtract`、`superPack`、`zipPack`、`cancel` 的既有参数、返回字段与错误码保持兼容；仅新增字段/可选值。
- 固定 release 签名不变，v0.0.33 可直接覆盖升级。
- 不修改天树刷机插件仓库。

## 验证

- `app` 单元测试全量通过：新增/更新用例覆盖 `payloadToSuper` 与旧路径逐字节等价（sparse/raw、直读与 DEFLATED ZIP）、无逻辑中间镜像、哈希不匹配/取消清理、压缩 payload 临时文件清理、`payloadInspect` 压缩字段、`zipPack auto`、工坊 feed 合并与更新筛选。
- 本机环境使用仓库自带 ARM64 aapt2 与 `-x buildDxlsNative -x buildScrcpyServer` 运行测试。
- 尚未在真机复核：真实大 OTA 的 `payloadToSuper` 耗时/写入量、Deflated ZIP 临时空间与速度、工坊角标与权限弹窗的实际交互。

## 文档

- [插件开发文档 v0.0.34](Dioxamine增强版插件开发文档-v0.0.34-完整版.md)
- [v0.0.33 发布说明](README-v0.0.33.md)
- [项目 README](../../README.md)
