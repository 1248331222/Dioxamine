# 九头蛇（Dioxamine 增强版）v0.0.21（payload 大分区并行）

包名：`io.github.rhythmcache.dioxamine.enhanced` · versionName `0.0.21` · versionCode `10021`
基于官方 v0.0.6 + 之前全部增强补丁，使用固定 release 签名。
APK SHA-256：`65c348cf368fd3840cd06246d36744be418e7703ecd723ad7fe67d45f48bf19c`

## v0.0.21 变更

- **payload 大分区并行**：并发调度单位从分区改为 operation，单个大分区内的多个
  operation 也会在最多 4 个线程间并行提取；只有一个 operation 时仍为单线程。
- 直接 `payload.bin` 或 ZIP 内 STORED payload 使用共享 `FileChannel` 位置读写，
  多个 operation 可同时写同一临时分区的非重叠 extent；按 operation 输出大小从大到小
  提交，减少最后一个大 operation 的拖尾。
- 结果 `threads` 返回实际并发上限；压缩 ZIP entry 仍自动回退顺序解压；数据哈希、
  分区哈希、进度、取消和 `.part` 清理语义不变。
- 限制：单个 operation 内部的压缩流不能拆分；最终整分区 SHA-256 仍逐分区串行。
- 输出到 `/sdcard` 等共享存储时仍受 FUSE 与存储带宽限制，实际速度可能低于 CPU 并行上限。
- 版本号 `0.0.21` / `10021`；固定 release 签名不变，v0.0.20 可直接覆盖升级。

## 验证

- `fastboot-kt` 单元测试 124 个通过（0 失败）。
- `app` 单元测试 195 个通过（0 失败），新增单分区 operation 并行、单 operation
  线程回退和并行失败清理测试。
- 本机 Debug 与 Release 构建成功；Release APK 使用固定 release 签名
  （证书 SHA-256 `9654a44c10e516f83fc6b1374e1a9d8ed3cbc2627d44761235467739ad4cb1a7`）。
- [v0.0.21 Release](https://github.com/1248331222/Dioxamine/releases/tag/v0.0.21)

## 文档

- [插件开发文档 v0.0.21 完整版](Dioxamine增强版插件开发文档-v0.0.21-完整版.md)
- [项目 README](../../README.md)
