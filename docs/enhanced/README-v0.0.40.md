# Dioxamine 增强版 v0.0.40 发布说明

- 版本：versionName `0.0.40` · versionCode `10040`
- 主题：Fastboot 继续对齐 AOSP：`fastboot-info.txt`、CLI 设备/帮助、AOSP 默认路径查找与 probe 测试

## 变更

- **`fastboot-info.txt`**：`flashall`/`update` 默认优先解析 `fastboot-info.txt`，支持 `version`、`if-wipe`、`flash`、`update-super`、`erase`、`reboot`；`--disable-fastboot-info` 回退 images 表。
- **AOSP 默认路径**：`update` 省略路径时查找当前目录 `update.zip`；`flashall` 省略目录时读取 `ANDROID_PRODUCT_OUT`；找不到按 AOSP 报错，不发明 `/sdcard` 默认路径。
- **CLI 兼容**：`-l devices` 映射到设备列表，`-h`/`help` 返回帮助，`-v` 接受；`devices` 不再是 unsupported。
- **AOSP Probe 测试**：新增 `FastbootAospProbeTest`，记录 `partition_ab`、slot-count=3、`--slot=all` 失败、`DioxOps.flashFile`、wipe、`--fs-options`、CLI、`android-info` 语法警告等 wire 行为。
- **文档**：插件开发文档、Fastboot API 文档、刷写用户指南、README、内置文档资产与取证报告同步更新至 v0.0.40。

## 已知留待下个版本

- optimized super 路径；
- `--set-active` 与任务精确顺序；
- response 超时/分包边界、sparse/resparse AOSP 向量、boot header 边界 probe；
- USB clear-halt 保留为 Android 平台等价（按用户确认 B）。

## 兼容性

- 固定 release 签名不变，v0.0.39 可直接覆盖升级。
- 版本号 `0.0.40` / `10040`。

## 文档

- [历史版本与发布记录](https://github.com/1248331222/Dioxamine/releases)
- [项目 README](../../README.md)
