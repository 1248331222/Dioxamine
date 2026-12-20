# 九头蛇（Dioxamine 增强版）v0.0.17（OTA payload / super 打包）

包名：`io.github.rhythmcache.dioxamine.enhanced` · versionName `0.0.17` · versionCode `10017`
基于官方 v0.0.6 + 之前全部增强补丁，使用固定 release 签名。
APK SHA-256：`a78935dfeb3b6a34f329c0e0c6864da18f1208c61ac9d0903679db66b8cd1691`

## v0.0.17 变更

- **OTA payload 原生解析**：新增 `dioxamine.archive.payloadInspect()`，直接读取
  `payload.bin` 或 ZIP 根目录的 `payload.bin`，不解压整个 OTA；返回 payload
  版本、是否完整、block size、分区列表、分区大小、哈希、操作数量和压缩类型。
- **payload 提取**：新增 `payloadExtract()`，支持完整 OTA v2 的 `REPLACE`、
  `REPLACE_BZ`、`REPLACE_XZ`、`ZSTD`、`ZERO`、`DISCARD`，支持多个
  `dst_extents`、分区选择、`overwrite`/`skipped`、数据块与完整分区
  SHA-256 校验。提取使用流式解压和 `.part` 临时文件，失败或取消会清理。
- **增量 payload 拒绝**：非完整 OTA、`minor_version != 0`、`partial_update`
  或 `SOURCE_*` 等不支持的 payload 返回 `isFull:false`，提取时抛
  `UNSUPPORTED_PAYLOAD`，避免把增量包误当完整包刷写。
- **super.img 打包**：新增 `dioxamine.archive.superPack()`，按 liblp 生成
  geometry、metadata header/tables、6 份 metadata、SHA-256 checksum、
  `_a`/`_b` 分区定义、`default`/`main_a`/`main_b` 组和 block device；
  默认 1 MiB 对齐，支持 sparse/raw 输出、AVBf warning 和回读校验。
- **插件进度与取消**：新增
  `window.__dioxamine_archive_task_progress(callbackId, payloadJsonString)`
  进度回调；`payloadExtract`/`superPack` 的 `onProgress` 返回
  `{taskId, phase, partition, current, total, percent, message}`。
  `archive.cancel(taskId?)` 可取消单个任务；不传 taskId 取消本插件全部活跃
  payload/super 任务。旧 `archive.extract` 进度格式不变。
- **能力探测**：`getHostCapabilities().archive` 增加
  `payloadInspect`、`payloadExtract`、`superPack`、`cancel`、
  `payloadCompression`、`superSparse` 字段；仍使用 `archive` 权限，共享存储
  路径仍需 `storage` 权限。
- 版本号 `0.0.17` / `10017`；固定 release 签名不变，v0.0.16 可直接覆盖升级。

## 验证

- `fastboot-kt` 单元测试 124 个通过（0 失败）。
- `app` 单元测试 180 个通过（0 失败），其中新增 payload/super 测试 14 个。
- 真实 OTA 样本：解析出 major version 2、36 个分区；提取 `boot`（64 MiB）
  并校验 SHA-256 通过。
- 真实 OTA 小分区：提取 10 个真实镜像，按默认 `superSize=0x2C0000000`
  打包为 sparse `super.img`；独立 Python 解析器核对 metadata 表项、checksum
  和 6 份副本，`simg2img` 可正常展开。
- 本机 Debug 与 Release 构建成功；Release APK 使用固定 release 签名
  （证书 SHA-256 `9654a44c10e516f83fc6b1374e1a9d8ed3cbc2627d44761235467739ad4cb1a7`）。
- [v0.0.17 Release](https://github.com/1248331222/Dioxamine/releases/tag/v0.0.17)

## 文档

- [插件开发文档 v0.0.17 完整版](Dioxamine增强版插件开发文档-v0.0.17-完整版.md)
- [项目 README](../../README.md)
