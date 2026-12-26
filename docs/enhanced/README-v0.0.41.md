# Dioxamine 增强版 v0.0.41 发布说明

- 版本：versionName `0.0.41` · versionCode `10041`
- 主题：Fastboot AOSP 细节收口：`fastboot-info` 补全、`--set-active` 顺序、boot header 向量对照

## 变更

- **`fastboot-info.txt` 细节**：`flash --apply-vbmeta` 触发 vbmeta 改写；`erase` 任务按 AOSP `WipeTask`（`partition-type` → erase → 尝试 format）执行；`UpdateOptions` 透传 `fsOptions`。
- **`--set-active` 顺序**：按 AOSP `FastBootTool::Main()` 的 immediate / queued 模型重排：immediate 命令 → `SetActive` → queued `flash`/`reboot`/`-w` wipe 任务。
- **AOSP 向量对照**：`BootImagePackerTest` 新增 v1（header_size 1648）与 v4（header_size 1584、signature_size 0）；新增 `--set-active` 组合 probe 与 `fastboot-info --apply-vbmeta` 测试；证据报告记录 response / sparse / boot header 测试映射。
- **optimized super**：确认保留普通 `update-super → resize → 逐分区 flash` 路径，不在本版本实现，报告/文档标注为 AOSP 可选优化缺失。
- **文档**：插件开发文档、Fastboot API 文档、README、内置文档资产和取证报告同步至 v0.0.41。

## 兼容性

- 固定 release 签名不变，v0.0.40 可直接覆盖升级。
- 版本号 `0.0.41` / `10041`。

## 文档

- [历史版本与发布记录](https://github.com/1248331222/Dioxamine/releases)
- [项目 README](../../README.md)
