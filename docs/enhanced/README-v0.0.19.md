# 九头蛇（Dioxamine 增强版）v0.0.19（payload / ZIP 并行加速）

包名：`io.github.rhythmcache.dioxamine.enhanced` · versionName `0.0.19` · versionCode `10019`
基于官方 v0.0.6 + 之前全部增强补丁，使用固定 release 签名。
APK SHA-256：`93e5925e8fe06eb1d67ba69e4e47fc7c91ba071904d11edf13c153d8a1ecc05f`

## v0.0.19 变更

- **payloadExtract 自动并行**：默认按分区并行解压，最多 4 线程；`threads` 可选
  `0`（自动）或 `1`–`4`。直接 `payload.bin` 和 ZIP 内 STORED payload 支持随机读取；
  压缩 ZIP entry 自动回退单线程。解压、数据块哈希、完整分区哈希、取消和 `.part`
  清理语义不变。
- **zipPack 自动并行**：多文件 deflate 默认最多 4 线程按文件压缩，再按原顺序组装
  标准 ZIP；`store` 和单文件仍走顺序路径。默认 `level` 从 6 改为 1（速度优先），
  需要更小体积可显式传 `level: 6`。
- **线程与能力**：`payloadExtract` / `zipPack` 结果新增 `threads` 实际使用值；
  `getHostCapabilities().archive` 增加 `zipThreads`、`payloadThreads`、
  `zipDefaultLevel`；非法 threads 抛 `INVALID_ARGUMENT`。
- 版本号 `0.0.19` / `10019`；固定 release 签名不变，v0.0.18 可直接覆盖升级。

## 验证

- `fastboot-kt` 单元测试 124 个通过（0 失败）。
- `app` 单元测试 191 个通过（0 失败），新增并行 zipPack / payloadExtract 测试。
- 并行与顺序输出逐字节对比：直接 payload、ZIP 内 STORED payload、多文件 deflate ZIP、
  Unicode、空目录/空文件、CRC、线程数校验、deflate ZIP 回退和取消清理。
- 本机 Debug 与 Release 构建成功；Release APK 使用固定 release 签名
  （证书 SHA-256 `9654a44c10e516f83fc6b1374e1a9d8ed3cbc2627d44761235467739ad4cb1a7`）。
- [v0.0.19 Release](https://github.com/1248331222/Dioxamine/releases/tag/v0.0.19)

## 文档

- [插件开发文档 v0.0.19 完整版](Dioxamine增强版插件开发文档-v0.0.19-完整版.md)
- [项目 README](../../README.md)
