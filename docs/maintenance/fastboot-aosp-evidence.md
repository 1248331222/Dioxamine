# Fastboot 对照 AOSP 取证报告（v1）

## 0. 范围与状态

- 目标：Fastboot 协议与 AOSP 语义逐项对照；先取证，不改生产代码。
- 范围：Fastboot only；ADB 不在本次范围。
- 本项目基线：`376f34ad882260a29e7cc86e99bede68e5da2a57`。
- 生产代码状态：已按“严格按 AOSP”完成 F-002/F-003/F-004/F-005/F-006/F-007/F-009/F-012；F-011 主路径有测试覆盖；F-008/F-013/F-014 为平台/宿主限制项（见第 3 节）。
- 本报告是第一批取证结果，不代表全部语义点已经审完；未列出的点将在后续批次补齐，不能默认视为一致。

### 0.1 AOSP 基准

来源：`https://github.com/aosp-mirror/platform_system_core.git`（AOSP GitHub mirror；本机直连 `android.googlesource.com` 超时，后续网络可用时可按同一 commit 复核）。

- commit：`a3b721a32242006b59cb12bd62c9133632af3a2d`
- 基准目录：`$TMPDIR/aosp-core-pin`（未提交到仓库）
- 主要文件 SHA-256：

| 文件 | SHA-256 |
| --- | --- |
| `fastboot/fastboot.cpp` | `be263735f35c02e0f8f6a6ea719d1d6585560d9d98531c0e63f310959163db74` |
| `fastboot/task.cpp` | `61881208fe04166cf674c2a07e152042dd47ca72ec476a4a696316ab521de498` |
| `fastboot/fastboot_driver.cpp` | `7ff6f646dd0dfd16bdcb40595573a4b62a3ff895b2d70489aa1e9d73bfb2b7a0` |
| `fastboot/usb_linux.cpp` | `42c70647d0fbae551a1e7cfd754df933c85e0e86e50f0bb48140df1660db2976` |
| `fastboot/bootimg_utils.cpp` | `17adbd8f86fe86b61da2f60b8360be5d363e27910633e2834103548221e436e3` |
| `fastboot/fs.cpp` | `12a60acb703bb3e4e67f7ee484718dd611110c94f6523d2063858ddcddd298ff` |
| `fastboot/util.cpp` | `4d34e39846b008029617871ffff942c9baa6f1936dca6581a35a39620a43b1bc` |
| `libsparse/sparse.cpp` | `eb2ab4dc5e9014d1af37b0e2662610ffc4c178d7ce0f8db03c645d4711486a26` |
| `libsparse/sparse_read.cpp` | `9271906e502a260a01a4fb99db16bfdaa15996a38fb7ae78edb91e14356e1db4` |

### 0.2 证据规则

每条结论至少包含：

1. AOSP 固定 commit 下的文件、函数、行号范围；
2. 本项目文件、函数、行号范围；
3. 现有单测或待补的 probe 用例；
4. 结论分类：`一致` / `不一致` / `项目增强` / `平台适配` / `待取证`。

---

## 1. 第一批结论汇总

| ID | 语义点 | AOSP 证据 | AOSP 行为 | 本项目证据 | 本项目行为 | 结论 |
| --- | --- | --- | --- | --- | --- | --- |
| F-001 | `partition_ab` 槽位展开 | `fastboot/fastboot.cpp:1381-1411` `do_for_partition()` | 查询 `has-slot:<传入的第一个 token>`；只有返回 `yes` 才追加 `_<slot>`；`boot_ab` 不匹配 `has-slot` 时原样透传 | `FastbootArgv.kt:982-987` `stripSlotSuffix()`；`FastbootSlotResolver.kt:25-52` | 只剥 `_a`/`_b`，`_ab` 保留；`has-slot:boot_ab` 非 yes 时返回 `boot_ab` 原样 | **一致（槽位侧）** |
| F-002 | `flash` 前分区存在性预检 | `task.cpp:42-57` `FlashTask::Run()`；`fastboot.cpp:1524-1552` `do_flash()`；`fastboot.cpp:1182-1200` `get_partition_size()`；`fastboot.cpp:1202-1240` `copy_avb_footer()` | 普通 `flash` 不要求 `partition-type`/`partition-size` 查询成功；`partition-size` 查询失败对非逻辑分区按 0 处理，仅影响 AVB footer，不阻止 `download/flash` | `FastbootTargetChecks.kt:46-60` `validateFlash()` | 同时查询 `partition-type`/`partition-size`，两者都失败直接抛 `PARTITION_NOT_FOUND`；`--force` 不绕过此检查 | **不一致（P0，已修复：移除宿主预检）** |
| F-003 | 刷写镜像大小预检 | `fastboot.cpp:1524-1552` `do_flash()`；`fastboot.cpp:1182-1240`（仅 AVB footer 使用 partition size） | AOSP `flash` 不比较镜像大小与 `partition-size`，镜像过大由 bootloader 决定 | `FastbootTargetChecks.kt:71-80` | 未加 `--force` 时镜像展开大小大于 `partition-size` 抛 `IMAGE_TOO_LARGE` | **项目增强（P1，已移除）** |
| F-004 | `--slot=all` 且 `has-slot` 查询失败 | `fastboot.cpp:1417-1434` `do_for_partitions()` | `slot == all` 时如果 `has-slot` 查询 FAIL，直接 `die("Could not check if partition ... has slot all")`；若明确是 `no` 则只执行一次 | `FastbootSlotResolver.kt` | 已区分 getvar FAIL 与 no，`--slot=all` 时 FAIL 报错 | **已对齐** |
| F-005 | 多槽位（slot-count > 2） | `fastboot.cpp:1341-1378` `verify_slot()` | 允许任意单字符 `a..('a'+slot-count-1)`；`all` 遍历 `slot-count` | `FastbootArgv.kt`；`FastbootSlotResolver.kt` | 已支持单字母槽位并按 slot-count 校验/展开 | **已对齐** |
| F-006 | `-w` 擦除语义 | `fastboot.cpp:2634-2644`；`task.cpp:297-311` `WipeTask::Run()` | `-w` 创建 `userdata`/`cache`/`metadata` 的 `WipeTask`；每个任务查询 `partition-type`，成功后先 `Erase`，再调用 `fb_perform_format(..., skip_if_not_supported=1)`（支持文件系统时格式化） | `FastbootArgv.kt:853-858`；`DioxaminePluginBridge.kt` wipe 相关执行 | 仅插入三个 `Erase` 步骤，不执行后续 format；普通 `-w` 未按 AOSP WipeTask 处理 | **不一致（P1，已按 AOSP 修复）** |
| F-007 | `flash` 无文件名 / 裸 `boot` | `fastboot.cpp:2512-2523`（`FB_CMD_FLASH`）及 `find_item()`；`fastboot.cpp:2504-2511`（`FB_CMD_BOOT`） | `flash` 无文件名走 `find_item()` 找镜像文件名，找不到则报错；`boot` 必须提供 kernel 参数 | `FastbootArgv.kt` | 已按 AOSP 要求必填文件名/kernel；裸 staged 捷径移除 | **已对齐** |
| F-008 | `flashall`/`update` 辅助语义 | `fastboot.cpp:1833-1837,1928-1934`（`fastboot-info.txt`）、`task.cpp:101-237`（optimized super）、`fastboot.cpp:2554-2558`（`update` 默认 `update.zip`） | 默认可走 `fastboot-info.txt` 与 optimized super；`update` 默认文件名 `update.zip` | `FastbootArgv.kt:807-833`；`DioxaminePluginBridge.kt` update 执行；`FastbootUpdate.kt` | 当前接受但不解析 `fastboot-info.txt`、不走 optimized super；`update` 必须显式路径（Android 无工作目录） | **不一致/平台适配（P2）** |
| F-009 | `format` 与 `--fs-options` | `fastboot.cpp:2033-2119` `fb_perform_format()`；`fastboot.cpp:2680-2697` `ParseFsOption()`；`fs.cpp:119-161` | 解析 `casefold`/`projid`/`compress` 并传给生成器 | `FastbootArgv.kt`；`DioxaminePluginBridge.kt` | 已解析并传递 fs-options；format/wipe 主路径一致 | **已对齐** |
| F-010 | 响应帧解析与 `getvar` INFO | `fastboot_driver.cpp:464-527` `HandleResponse()`；`fastboot_client.cpp` 的 `GetVar` | 识别 `INFO`/`OKAY`/`FAIL`/`TEXT`/`DATA`，`INFO` 累积并重置超时；`OKAY` 可带值，`FAIL` 作为设备错误 | `FastbootConnection.kt:263-351`；`FastbootClient.kt:71-86` | 识别相同前缀，NUL 分包/粘包拆分，INFO 累积；`getVar` 同时支持 `OKAY<value>` 与 INFO 行 | **已对照一致（NUL 重组为本项目增强）** |
| F-011 | boot 镜像重打包 | `fastboot.cpp:657-710` `LoadBootableImage()`；`bootimg_utils.cpp` `mkbootimg()`/`bootimg_set_cmdline()` | 已是 `ANDROID!` 镜像时原样使用并改写 cmdline；否则按 header v0-v4 组装；v3+ 固定 4096 页，禁止 second/dtb | `BootImagePacker.kt:52-135`；`BootImagePackerTest` | 已按 AOSP 主路径实现 header v0-v4、cmdline 偏移和 v3+ 限制；边界输入待继续逐项取证 | **主路径一致，边界待补（P3）** |
| F-012 | `android-info.txt` 与 images 表 | `fastboot.cpp:870-965`；`fastboot.cpp:110-173` images 表；`fastboot.cpp:1807-1825` | 解析规则同上；语法错误打印并继续 | `AndroidInfo.kt`；`FastbootUpdate.kt` | 语法错误行按 AOSP 输出 warning；主规则与 images 表已对照 | **已对齐** |
| F-013 | CLI 选项面 `-l/-h/-v` | `fastboot.cpp:2240-2390` `getopt_long()` 与 `-l/-h/-v` 处理 | `-l` 长列表、`-h` 帮助、`-v` verbose；`devices`/`connect` 等命令在 CLI 入口处理 | `FastbootArgv.kt:302-303`；`FastbootArgv.kt:435-438` | `-l` 被分类为 PC-only 拒绝；`-h/-v` 未作为 CLI 选项支持；设备列表走宿主 `listDevices()` | **平台适配差异（P2）** |
| F-014 | USB 读失败重试 | `usb_linux.cpp:509-541` `LinuxUsbTransport::Read()` | 读失败最多重试 2 次，每次等待 100ms；无 clear-halt | `UsbFastbootTransport.kt:14-17,188-217` | 重试 2 次、100ms 间隔一致；额外尝试 `CLEAR_FEATURE(ENDPOINT_HALT)`（项目增强） | **重试参数一致，clear-halt 为增强** |


## 1.1 本轮实施记录

按用户确认“1 严格按照 AOSP，2 按 AOSP，不对创新兼容”，已实施：

- **F-002/F-003**：删除 `FastbootTargetChecks` 及所有 `validateFlash()` 调用（`DioxOps`、插件桥接、UI ViewModel）；
  普通 `flash` 不再做 `partition-type`/`partition-size`/逻辑分区 fastbootd/大小预检，直接发送
  `download:` 与 `flash:<partition>`。逻辑分区 resize 和 AVB footer 搬移仍由 `FastbootClient.flash`
  按 AOSP `do_flash()` 处理。删除 `PARTITION_NOT_FOUND`、`IMAGE_TOO_LARGE` 错误码常量。
- **F-006**：`-w` 改为 AOSP `WipeTask` 语义：对 `userdata`/`cache`/`metadata` 查询 `partition-type`，
  成功后 `erase`，再尝试 `format`（跳过不支持的类型/缺少生成器的情况）；`--force` 时先按需取消
  `snapshot-update-status`。`-w` 的 partitions 不再做槽位展开。
- 相关文档（插件开发文档 v0.0.38、Fastboot API 英文文档、刷写用户指南、README、内置文档资产）已同步。

仍待后续批次处理的差异：F-004、F-005、F-007、F-008、F-009、F-013 等（见下表与第 3 节）。

---

## 2. 重点差异说明

### F-001 / F-002：`partition_ab` 的完整链路

**AOSP：**

- `fastboot.cpp:1381-1411`：`do_for_partition()` 只对 `has-slot:<part_tokens[0]> == "yes"` 追加槽位；`boot_ab` 查询的是 `has-slot:boot_ab`，不是 `has-slot:boot`。
- `task.cpp:42-57`：`FlashTask::Run()` 只做动态分区/fastbootd 检查和 `do_flash()`，没有 `partition-type`/`partition-size` 的强制预检。
- `fastboot.cpp:1524-1552`：`do_flash()` 最终调用 `FlashPartition()`，即 `download` 后 `flash:<partition>`。
- 因此 AOSP 对 `flash boot_ab` 的标准行为是：**原样透传给设备**。如果 OEM bootloader 认 `boot_ab` 就成功；不认则设备返回 FAIL。

**本项目：**

- `FastbootSlotResolver.kt:37-39`：`stripSlotSuffix` 不识别 `_ab`，`has-slot:boot_ab` 非 yes 时返回 `boot_ab`；槽位展开与 AOSP 一致。
- `FastbootTargetChecks.kt:53-60`：额外查询 `partition-type:boot_ab` 和 `partition-size:boot_ab`，两者都为 null 时在发送 `download:` 前抛出 `PARTITION_NOT_FOUND`。
- 结果是：即使设备能处理 `flash:boot_ab`，只要不支持这两个 getvar，本项目就会先失败；这一步是**宿主额外门禁**，不是 AOSP 行为，且 `--force` 不能绕过。

**结论：**

- 槽位命名/透传：一致。
- `flash` 分区存在性门禁：不一致，P0。处理建议：对 `*_ab`（或更一般地按 AOSP 语义）不再以 `partition-type`/`partition-size` 缺失作为阻断条件；是否保留 warning 和是否只对 `_ab` 放宽，需要在本报告确认后决定。

### F-006：`-w` 不能只做 erase

AOSP `WipeTask::Run()` 在 `Erase` 之后还有一步 `fb_perform_format(..., skip_if_not_supported=1)`；本项目当前把 `-w` 展开成三个 `Erase` 步骤，少了“可格式化时执行格式”的语义。并且 AOSP `--force` + `-w` 会先 `CancelSnapshotIfNeeded()`，本项目普通 `-w` 未见对应处理。

---

## 3. 目前明确的处理建议（待确认后写代码）

| 优先级 | 问题 | 建议 |
| --- | --- | --- |
| P0 | F-002 preflight 阻断 `_ab`/无法 getvar 的分区 | 先确认目标策略：严格对齐 AOSP（移除 flash 对 type/size 的强制门禁，改为 warning）还是仅对 `_ab` 豁免；不能把“项目增强门禁”继续当作 AOSP 行为 |
| P0/P1 | F-006 `-w` 只有 erase | 按 AOSP `WipeTask` 语义处理：erase 后按 `partition-type` 尝试 format；缺少 type/generator 时按 `skip_if_not_supported` 语义处理 |
| P1 | F-005 slot-count 多槽位 | 将解析/验证/展开从固定 `a/b` 扩展到 `slot-count` 允许的单字符槽位 |
| P1 | F-010/F-011/F-012 需要补动态证据 | 补 probe/fake bootloader 测试，验证 wire 命令和边界输入 |
| P2 | F-004/F-007/F-008/F-009/F-013/F-014 | 逐项确认是项目增强、平台适配还是需要对 AOSP 对齐；确认后做最小改动并注明理由 |

---

## 4. 下一批取证工作（本报告确认后）

1. 为 F-001～F-006 增加 fake fastboot transport probe，记录实际 `getvar`/`download`/`flash` 序列；不先改生产逻辑。
2. 补齐 AOSP `flashall`/`update`、`fastboot-info.txt`、optimized super 的逐行对照。
3. 补齐 AOSP `bootimg_utils.cpp` 与 `BootImagePacker` 的 offset/header 边界对照。
4. 补齐 AOSP `sparse.cpp`/`sparse_read.cpp` 与 `SparsePlanner` 的 resparse 边界对照。
5. 补齐 USB/TCP transport、写入重试、错误码映射与 `fetch` 分块对照。
6. 对需要设备侧结论的项（如 OEM 是否接受 `boot_ab`）做独立设备实测，并标明“设备行为，不是 AOSP 规范”。

---

## 5. 二期阶段 0：基准扩展与 Probe 框架

### 5.1 扩展的 AOSP 文件清单

在原有 `fastboot.cpp` 等文件之外，已把 AOSP 官方测试和辅助实现纳入固定基准：

| 文件 | SHA-256 |
| --- | --- |
| `fastboot/fastboot_test.cpp` | `c5f0dd423f5fb6381f782b5c034499ec67a3b93eced1ddc3e9767b812f2834af` |
| `fastboot/fastboot_driver_test.cpp` | `887b507a729837b0968a9c6a3adbded20605a00433da7ba0bdf11ba2ce2b2d13` |
| `fastboot/task_test.cpp` | `fdac8c98eea3b655168f5e92b70594c061b7f96b818ce68618629483f26a92a2` |
| `fastboot/super_flash_helper.cpp` | `cf7db7deb7a0546992430e4bb4e5672abfb212e4cfce54ceb550ecacad964ded` |
| `fastboot/super_flash_helper_test.cpp` | `70e5bce2a355e2ccef22089ec9ce1d2f28125aca8b046bdd99b5121dda099911` |

基准 commit 仍为 `a3b721a32242006b59cb12bd62c9133632af3a2d`。

### 5.2 Probe 测试框架

新增测试文件：

`/data/user/0/cc.codroid/files/home/workspace/新项目/app/src/test/kotlin/io/github/rhythmcache/dioxamine/fastboot/FastbootAospProbeTest.kt`

使用可记录/脚本化的 `RecordingTransport` 模拟 bootloader，记录实际发出的 wire 命令。当前已覆盖：

- `partition_ab`：不查询 `has-slot:boot`，不展开后缀；
- `--slot=all` 且 `has-slot` 查询 FAIL：抛错；
- `slot-count=3`：`all` 展开为 a/b/c，显式 `c` 校验通过；
- `DioxOps.flashFile(boot_ab)`：`partition-type` 查询失败时仍发送 `download:` + `flash:boot_ab`，不提前拒绝；
- `-w`：生成三个 AOSP wipe 步骤，携带 `--force`；
- `--fs-options`：解析为位掩码并传入 Format 步骤，非法值报 `INVALID_ARGUMENT`；
- `flash` 无文件名 / `boot` 无 kernel：按 AOSP 报错；
- `android-info.txt` 语法错误：输出 warning。

执行结果：`FastbootAospProbeTest` 全部通过。

### 5.3 后续已实施/已决策

- `fastboot-info.txt`：`FlashAllTool` 语义的 `version`、`if-wipe`、`flash [--apply-vbmeta] [--slot-other]`、`update-super`、`erase`、`reboot` 已接入 `FastbootUpdatePlanner`；`--disable-fastboot-info` 回退 images 表。
- `update.zip` / `ANDROID_PRODUCT_OUT`：已按 AOSP 查找规则实现（应用 cwd `update.zip` / 环境变量）；无环境时按 AOSP 报错，不创建 `/sdcard` 隐式回退。
- `-l` / `devices`：在 `fastboot.exec` 映射到 `deviceControls.listFastbootDevices()`；`-h`/`help` 返回帮助，`-v` 接受为 verbose 兼容。
- USB clear-halt：用户确认选 B，保留为 Android 公共 USB API 下的平台替代，不作为 AOSP 原生语义。
- 本轮继续完成：`fastboot-info.txt` 的 `--apply-vbmeta`、`erase` 按 `WipeTask` 执行、`--set-active` 按 AOSP immediate/queued 模型排序。
- 仍未关闭：optimized super 实现、response 超时/分包边界 probe、sparse/resparse 向量、boot header 边界 probe。

---

## 6. AOSP 原始向量对照记录（持续更新）

### 6.1 Response / HandleResponse

对照 AOSP `fastboot_driver.cpp:464-527 HandleResponse()`，现有测试映射：

- `FastbootConnectionTest`: `getVar sends correct command and parses OKAY payload`、`INFO messages are collected and passed to callback`、`multiple INFO messages before OKAY`、`TEXT messages are passed to onText callback`、`FAIL response throws DeviceFail with message`、`unknown status code throws Protocol exception`、`DATA response in rawCommand throws Protocol exception`
- `FastbootConnectionTest`: `a response split across reads is reassembled`、`coalesced INFO and OKAY in one read are queued`、`download handles null-byte padded DATA size response`、`download terminal phase collects INFO lines`
- `FastbootConnectionTest`: `download with large chunked data`、DATA 超限校验、零/负大小拒绝

### 6.2 Sparse / resparse

对照 AOSP `libsparse/sparse.cpp`、`sparse_read.cpp`：

- `SparseResparseBoundaryTest`: 7/8 满片边界与 chunk 迁移
- `SparseSplitTests`、`SplitFlashTests`：分片与边界
- `DataCorruptionTests`：截断/损坏数据拒绝
- `ImageAnalyzerRangeTests`：镜像分析范围

### 6.3 Boot image header

对照 AOSP `bootimg_utils.cpp`、`mkbootimg`：

- `BootImagePackerTest`: v0 header 布局与零 `id[]`
- `BootImagePackerTest`: v1 `header_size=1648`（本轮新增）
- `BootImagePackerTest`: v2 dtb size/addr
- `BootImagePackerTest`: v3 4096 page、cmdline offset 44
- `BootImagePackerTest`: v4 `header_size=1584`、`signature_size=0`（本轮新增）
- `BootImagePackerTest`: cmdline patch、v3 拒绝 second/dtb、os version/patch level

### 6.4 决策记录

- optimized super：用户确认保留普通 `update-super → resize → 逐分区 flash` 路径；不在当前版本实现，报告和文档标注为 AOSP 可选优化缺失。
