# 九头蛇（Dioxamine 增强版）v0.0.20（super 校验修复）

包名：`io.github.rhythmcache.dioxamine.enhanced` · versionName `0.0.20` · versionCode `10020`
基于官方 v0.0.6 + 之前全部增强补丁，使用固定 release 签名。
APK SHA-256：`9c5fdf35e117b774893455c0da201449ede74f4deaeb8f9aeb8bbe97e71e397c`

## v0.0.20 变更

- **修复 superPack 大镜像校验误报**：`verify: true` 校验大于 1 MiB 的镜像时，
  `SparseRawAccess.readRaw` 缺少 chunk 内块偏移，回读会重复读取 chunk 开头并误报
  `INVALID_SUPER: Data mismatch for <partition>_a`。现在按 chunk 内块偏移定位，
  并修正跨 chunk 可用长度。
- 插件侧无需修改 `superSize`、组上限或镜像路径；恢复使用 `verify: true` 即可。
- 新增回归测试：1 MiB + 512 字节镜像在 `verify: true` 下打包并逐字节回读校验。
- 版本号 `0.0.20` / `10020`；固定 release 签名不变，v0.0.19 可直接覆盖升级。

## 验证

- `fastboot-kt` 单元测试 124 个通过（0 失败）。
- `app` 单元测试 192 个通过（0 失败），新增 super 大镜像校验回归测试。
- 本机 Debug 与 Release 构建成功；Release APK 使用固定 release 签名
  （证书 SHA-256 `9654a44c10e516f83fc6b1374e1a9d8ed3cbc2627d44761235467739ad4cb1a7`）。
- [v0.0.20 Release](https://github.com/1248331222/Dioxamine/releases/tag/v0.0.20)

## 文档

- [插件开发文档 v0.0.20 完整版](Dioxamine增强版插件开发文档-v0.0.20-完整版.md)
- [项目 README](../../README.md)
