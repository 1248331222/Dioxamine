# Dioxamine 增强版 v0.0.39 发布说明

- 版本：versionName `0.0.39` · versionCode `10039`
- 主题：Fastboot 按 AOSP 语义对齐（移除宿主创新预检、`-w` 对齐 WipeTask、多槽位/`--fs-options` 等）

## 变更

- **移除 Flash 宿主预检**：普通 `flash` 不再由宿主查询 `partition-type`/`partition-size`、不再比较镜像大小、不再做逻辑分区 fastbootd 门控；按 AOSP 直接发送 `download:` + `flash:<partition>`，由 bootloader 返回结果。`partition_ab` 等 OEM 别名原样透传。逻辑分区 resize 与 AVB footer 搬移仍由 `FastbootClient.flash` 按 AOSP `do_flash()` 处理。
- **`-w` 对齐 AOSP WipeTask**：对 `userdata`、`cache`、`metadata` 查询 `partition-type` 后 `erase`，再按支持的文件系统尝试 `format`（缺少类型/生成器时跳过格式化）；`--force` 时按需取消 snapshot。wipe 任务不做槽位展开。
- **槽位语义**：支持 `slot-count > 2` 的单字母槽位；`--slot=all` 且 `has-slot` 查询失败时按 AOSP 报错；显式槽位按 `slot-count` 校验。
- **`--fs-options`**：解析 `casefold`、`projid`、`compress` 并传给 `mke2fs` / `make_f2fs`。
- **命令参数对齐**：`flash <partition> <file>` 与 `boot <kernel> [ramdisk [second]]` 按 AOSP 要求必填文件名/kernel；不再保留已 stage 镜像的裸命令捷径。`android-info.txt` 语法错误行按 AOSP 输出 warning。
- **文档**：插件开发文档、Fastboot API 文档、刷写用户指南、README 与内置文档资产同步至 v0.0.39。

## 兼容性

- 固定 release 签名不变，v0.0.38 可直接覆盖升级。
- 版本号 `0.0.39` / `10039`。
- 剩余平台差异：`fastboot-info.txt`、optimized super、`update.zip` 默认路径在当前 Android 宿主不可用或未实现；`-l/-h/-v` 为 CLI 平台差异；USB clear-halt 为 Android 公共 USB API 下的等价处理。

## 文档

- [历史版本与发布记录](https://github.com/1248331222/Dioxamine/releases)
- [项目 README](../../README.md)
