# Dioxamine 增强版 v0.0.37 发布说明

- 版本：versionName `0.0.37` · versionCode `10037`
- 主题：Fastboot 协议命令全量补齐（`flashall`/`update`、`flash:raw`、boot 重打包、`format`、USB 重试）

## Fastboot 变更

- **`flashall [dir]` / `update <zip>`**：读取并校验 `android-info.txt`（`require`/`reject`、`require-for-product`、
  `product`/`board` 别名、`|` 多选、末尾 `*` 前缀、`partition-exists`），失败报 `ANDROID_INFO_MISMATCH`
  （`partition-exists` 不因 `--force` 放行）。按 AOSP images 表刷写：boot-critical → `super_empty.img` 的
  `update-super` → 普通 OS 分区；`*_other.img` 刷副槽（`--skip-secondary` 跳过），`ImageType::Extra` 不参与。
  通过 `super_empty.img` 的 liblp metadata 判断动态分区，必要时自动进入 fastbootd 并等待重连，每个动态分区
  首次刷写前 resize 到 0。支持 `--slot`、`--set-active`、`-w`、`--force`、`--disable-verity`/
  `--disable-verification`、`--skip-reboot`、`--exclude-dynamic-partitions`、`--disable-fastboot-info`、
  `--disable-super-optimization`。新增 `ZIP_INVALID`。
- **boot 镜像重打包**：`boot KERNEL [RAMDISK [SECOND]]`、`flash:raw PARTITION KERNEL ...`、`bootFile` 的
  `base/cmdline/dtb/ramdisk` 均支持。内核已是 `ANDROID!` 镜像时原样使用并支持 `-c`/`--cmdline` 原地改写
  （v0-v2 偏移 64，v3+ 偏移 44），同时给 ramdisk 报 `BOOT_IMAGE_INVALID`。新建镜像支持 header v0-v4，
  默认值与 fastboot 一致；v3/v4 固定 4096 页且禁止 second/dtb，`--dtb` 仅 v2。支持 `-b`/`--base`、
  `-c`/`--cmdline`、各 `*-offset`、`--page-size`、`--header-version`、`--os-version`/`--os-patch-level`、
  `--dtb`、`--ramdisk`、`--board`。
- **`format[:fs[:size]]`**：按 AOSP `fb_perform_format()` 查询 `partition-type`/`partition-size`，仅支持
  ext4/f2fs，通过 `PATH` 的 `mke2fs`/`make_f2fs` 生成镜像后刷入；缺失或类型不支持报 `FORMAT_UNSUPPORTED`。
- **其他对齐**：`flash <partition>` 省略文件时复用设备已 stage 镜像；裸 `boot` 启动已 stage 镜像；
  `fetch` 输出文件必填；`--force` 跳过逻辑分区 fastbootd 门控，逻辑分区不做 `partition-size` 比较；
  USB 读失败重试 2 次（100 ms）并尝试 clear-halt，写失败同样 clear-halt，诊断含重试/失败计数
  （公共 API 无 `USBDEVFS_RESET`）。新增 `BOOT_IMAGE_INVALID`、`FORMAT_UNSUPPORTED`。

## 兼容性与文档

- `getHostCapabilities().fastboot` 新增 `flashRaw`、`updatePackages`、`format`，`bootOptions` 为 `true`。
- 固定 release 签名不变，v0.0.36 可直接覆盖升级。
- 插件开发文档更新至 v0.0.37 并重新生成内置 HTML/纯文本；Fastboot API 英文文档、README 与 changelog 同步。

## 验证

- `:fastboot-kt:test`、app fastboot/core 相关测试、`:app:assembleDebug` 通过。
- 未在真机复核：fastbootd 重连、`super_empty.img` 动态分区、`flash:raw`/`boot` 重打包、`format` 生成器路径。
- 本机环境限制：`PayloadArchiveTest` 因 `zstd-jni` 缺少 `libpthread.so.0` 无法运行，与本次改动无关。

## 文档

- [历史版本与发布记录](https://github.com/1248331222/Dioxamine/releases)
- [项目 README](../../README.md)
