# Dioxamine 增强版 v0.0.37 发布说明

- 版本：versionName `0.0.37` · versionCode `10037`
- 变化：Fastboot 协议命令全量补齐（`flashall`/`update`、`flash:raw`、boot 重打包、`format`、USB 重试）

## v0.0.37 变更

### Fastboot 协议

- **`flashall [directory]` / `update <zip>`**：新增 update 包执行路径。
  - 读取并校验 `android-info.txt`（`require`/`reject`、`require-for-product`、`product`/`board` 别名、`|` 多选、末尾 `*` 前缀匹配、`partition-exists`），不满足报 `ANDROID_INFO_MISMATCH`，`--force` 可继续。
  - 按 AOSP `images` 表顺序刷写：boot-critical 分区 → `super_empty.img` 的 `update-super` → 普通 OS 分区；`*_other.img` 刷到副槽，`--skip-secondary` 可跳过；`ImageType::Extra` 不参与。
  - 通过 `super_empty.img` 的 liblp metadata 判断动态分区：非 fastbootd 时自动 `reboot fastboot` 并等待重连，每个动态分区首次刷写前 resize 到 0（AOSP `AddResizeTasks`）。
  - 支持 `--slot`、`--set-active`、`-w`（含 `update-super:wipe`）、`--force`、`--disable-verity`/`--disable-verification`、`--skip-reboot`、`--exclude-dynamic-partitions`、`--disable-fastboot-info`、`--disable-super-optimization`。
  - 新增 `ANDROID_INFO_MISMATCH`、`ZIP_INVALID` 错误码。
- **boot 镜像重打包**：`boot KERNEL [RAMDISK [SECOND]]`、`flash:raw PARTITION KERNEL [RAMDISK [SECOND]]`、`bootFile` 的 `base/cmdline/dtb/ramdisk` 选项全部支持。
  - 按 AOSP `LoadBootableImage()`：内核已是 `ANDROID!` boot 镜像时原样使用，`--cmdline`/`-c` 原地改写（v0-v2 偏移 64，v3+ 偏移 44）；boot.img 同时给 ramdisk 报 `BOOT_IMAGE_INVALID`。
  - 新建 boot 镜像支持 header v0-v4，默认值与 fastboot 一致（base `0x10000000`、kernel offset `0x8000`、ramdisk offset `0x01000000`、second offset `0x00f00000`、tags offset `0x100`、dtb offset `0x01100000`、page 2048）；v3/v4 固定 4096 页，禁止 second/dtb；`--dtb` 仅 header v2。
  - 支持 `-b`/`--base`、`-c`/`--cmdline`、`--kernel-offset`、`--ramdisk-offset`、`--second-offset`、`--tags-offset`、`--dtb-offset`、`--page-size`、`--header-version`、`--os-version`、`--os-patch-level`、`--dtb`、`--ramdisk`、`--board`。
- **`format[:fs[:size]] <partition>`**：不再静默降级为 erase。按 AOSP `fb_perform_format()` 查询并校验 `partition-type` / `partition-size`，仅支持 ext4/f2fs，通过 `PATH` 中的 `mke2fs` / `make_f2fs` 生成镜像后刷入；缺失生成器或类型不支持报 `FORMAT_UNSUPPORTED`。
- **`flash` 与 `boot` 的 staged 复用**：`flash <partition>` 省略文件名时刷入设备上已下载的镜像；裸 `boot` 启动设备上已 stage 的镜像。
- **`fetch` 对齐 AOSP**：输出文件改为必填（`fetch <partition> <destPath>`）。
- **刷写前检查修正**：`--force` 同时跳过逻辑分区的 fastbootd 门控；逻辑分区由 fastbootd resize，不做 `partition-size` 比较。
- **USB 传输健壮性**：读失败按 AOSP 重试 2 次（100 ms 间隔），并尝试 `CLEAR_FEATURE(ENDPOINT_HALT)`；写失败也尝试 clear-halt；诊断信息包含读重试/失败次数。Android 公共 USB API 无 `USBDEVFS_RESET`。
- 新增错误码：`ANDROID_INFO_MISMATCH`、`ZIP_INVALID`、`BOOT_IMAGE_INVALID`、`FORMAT_UNSUPPORTED`。

### 兼容性

- `getHostCapabilities().fastboot` 新增 `flashRaw`、`updatePackages`、`format`，`bootOptions` 改为 `true`。
- 固定 release 签名不变，v0.0.36 可直接覆盖升级。
- 版本号 `0.0.37` / `10037`。

### 文档

- 插件开发文档更新至 v0.0.37，并重新生成 APK 内置 HTML / 纯文本。
- 英文 Fastboot API 文档、README 与 changelog 同步更新。

## 验证

- `:fastboot-kt:test` 通过。
- app fastboot / core 相关测试通过。
- `:app:assembleDebug` 通过。
- 未在真机复核：`flashall`/`update` 的 fastbootd 重连、`super_empty.img` 动态分区、`flash:raw`/`boot` 重打包与 `format` 生成器路径需真机验证。
- 已知环境限制：`PayloadArchiveTest` 在本机因 `zstd-jni` 原生库缺少 `libpthread.so.0` 无法运行，与本次改动无关。

## 文档

- [历史版本与发布记录](https://github.com/1248331222/Dioxamine/releases)
- [项目 README](../../README.md)
