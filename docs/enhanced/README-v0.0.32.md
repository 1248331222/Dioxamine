# Dioxamine 增强版 v0.0.32 发布说明

- 版本：versionName `0.0.32` · versionCode `10032`
- 变化：Fastboot 协议与 AOSP 对齐；修复无线自配对通知栏输入配对码

## v0.0.32 变更

### Fastboot（与 AOSP 对齐）

- 设备未报告 `max-download-size` 时不再回退 256 MiB，按 AOSP 直接发送原镜像；只有报告了限制且镜像超过限制时才分片。
- 逻辑分区在下载前按展开后的 `image_size` 发送一次 `resize-logical-partition`。
- raw 镜像末尾为 `AVBf` 时，按 AOSP 把 AVB footer 搬到分区末尾（新增 `AvbFooterRelocatedSource`）。
- `fetch` 先读取 `max-fetch-size` 与 `partition-size`，再循环 `fetch:<partition>:<offset>:<size>` 分块拉取；设备未报告 `max-fetch-size` 时明确返回不支持。
- vbmeta 分区名按 AOSP 的 `EndsWith` 规则匹配（`vbmeta` / `vbmeta_a` / `vbmeta_b`，`vbmeta_system` 不匹配），`flags` 仅对低字节按位 OR，保留其它位。
- Fastboot over TCP 增加读超时。

### 无线调试

- 修复「自无线配对」通知栏输入配对码不出现的问题：此前以 `attachService = false` 启动，未启动配对通知服务；改为启动后通知栏可输入配对码/端口。

### 构建与文档

- 修复 ARM64 构建脚本 `fetch-aapt2-arm64.sh`：下载文件名含冒号、解包文档软链接失败。
- 更新插件文档与 Fastboot API 文档以反映上述行为。

版本号 `0.0.32` / `10032`；固定 release 签名不变，v0.0.31 可直接覆盖升级。

## 验证

- `fastboot-kt` 单元测试 129 个、`app` 单元测试 208 个，全部通过。
- 本地 debug 冒烟包（非发布签名）SHA-256：`5a61dfa494abc94f53cf09dbeb9cdf1be01f5b937bbbac24474fd8a683dfce56`。
- 以下未在真机复核：fastboot 对真实目标的刷写 / AVB footer / fetch / vbmeta 行为，以及自无线配对通知栏输入的实际连通。
- Release APK 由 GitHub Actions 使用固定 release 签名构建（证书 SHA-256
  `9654a44c10e516f83fc6b1374e1a9d8ed3cbc2627d44761235467739ad4cb1a7`）。

## 文档

- [插件开发文档 v0.0.31 完整版](Dioxamine增强版插件开发文档-v0.0.31-完整版.md)
- [项目 README](../../README.md)
