# Dioxamine 增强版 v0.0.33 发布说明

- 版本：versionName `0.0.33` · versionCode `10033`
- 变化：原生 XZ 解压、打包/解压去除重复读盘与串行校验、CI 构建提速

## v0.0.33 变更

### 性能

- **原生 XZ 解压**：新增 `NativeXz` / `NativeXzInputStream`，arm64-v8a 通过 JNI
  调用预编译 `liblzma.so` 流式解码；其余 ABI、JVM 单测或加载失败时自动回退纯 Java
  `XZInputStream`，行为与功能一致。实测 payload 解压完整链路 103 MB/s，纯 Java 为
  67.7 MB/s，约 1.52x；裸 liblzma 为 116.6 MB/s。
- **super 打包去重复读盘**：raw 模式在写入时顺带流式计算整文件 SHA-256（空洞按零计入），
  删除写完后再整读一遍 `sha256File` 的流程；`verifyOutput` 复用输出/源缓冲，去掉每块
  的 `ByteArray` 分配与拷贝。校验语义不变。
- **payload 收尾校验并行**：解压后逐分区 SHA-256 校验改为最多 4 线程并行（单分区仍走
  单线程），每个字节仍会被计算和比对。
- **投屏复用**：启动 scrcpy 前先 `stat` 真机上的 `scrcpy-server.jar`，大小一致则跳过
  重复推送；固定等待由 300ms 缩短到 120ms，由原有 socket 重试兜底。

### 构建与 CI

- 单元测试与打包合并为一次 `./gradlew testDebugUnitTest assembleDebug|Release --build-cache`
  调用，并启用 `org.gradle.caching`。
- 移除 NDK 缓存步骤：GitHub 镜像自带 NDK，缓存上传每任务反而多花 80–185s。
- 对比（同一仓库、同 runner）：`CI Build` 总时长 7m39s → 中位 5m03s（约 1.5x）；
  debug 任务 6m25s → 2m49s（2.28x）；release 任务 7m30s → 4m50s（1.55x）。

### 兼容性

- **Fastboot 协议未改动**（`fastboot-kt`、`UsbFastbootTransport`、`UsbBulkWriter` 均未修改）。
- 固定 release 签名不变，v0.0.32 可直接覆盖升级。
- 原生库仅 `arm64-v8a`；其 `liblzma.so` 为 4KB 页对齐，当前设备为 4KB 页；未来 16KB
  页设备需要 16KB 对齐版本。

## 验证

- `app` 单元测试全量通过；`NativeXzLocalTest` 用与打包库相同的 C 源构建的 glibc
  版本做了真实 JNI 往返（3 MiB 随机数据，逐字节一致）。
- `ktlintCheck` 通过；R8 mapping 确认 `NativeXz` 类名未混淆（JNI 符号可解析）。
- CI 实际产出 APK 已核对：含 `lib/arm64-v8a/libdioxamine_xz.so` 与 `liblzma.so`，
  签名证书 SHA-256 `9654a44c10e516f83fc6b1374e1a9d8ed3cbc2627d44761235467739ad4cb1a7`。
- 以下未在真机复核：真实 payload 的解压耗时、fastboot 刷写吞吐、冷启动与投屏首帧。

## 文档

- [v0.0.32 发布说明](README-v0.0.32.md)
- [项目 README](../../README.md)
