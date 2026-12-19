# Dioxamine 增强版 v0.0.16（Fastboot 大文件刷写优化）

包名：`io.github.rhythmcache.dioxamine.enhanced` · versionName `0.0.16` · versionCode `10016`
基于官方 v0.0.6 + 之前全部增强补丁，使用固定 release 签名。
APK SHA-256：`936005d10698cbc06cbbdea0216edab9ff9af5fc899bb7eebcdc25c1fd006f62`

## v0.0.16 变更

- **USB 传输对齐 AOSP/Termux fastboot**：USB 批量写入从每次 512B/4KB 改为 16 KiB 起步、
  成功后放大到 64/256 KiB，失败时减半重试当前数据；读取按 16 KiB。10GB 级别镜像的传输
  速度不再受每 512 字节一次调用限制。
- **刷写等待超时修正**：普通命令仍使用 30 秒响应超时；刷写/擦除等待设备写盘改为最长
  10 分钟（收到 `INFO`/`TEXT` 时会自然重置读取超时），避免大分片写盘超过 10 秒时被误判为
  USB I/O 失败。USB 读取超时可通过传输层按阶段配置。
- **取消更可靠**：取消正在刷写的操作会中断当前 USB 连接上的阻塞读写；设备通常需要重新连接。
- **raw 大镜像流式分片**：不再先完整扫描整个镜像并生成全部分片计划。按设备分片上限切成
  固定块范围的片，后台扫描下一片、前台发送当前片；内存只保留当前片和下一片。
- **快速切片判断**：镜像启动时抽样重复/零块比例；占比低于 12.5% 时跳过分片扫描直接按 RAW
  分片发送，否则逐片扫描并保留 FILL 压缩。
- **JSON 进度回调节流**：插件 Fastboot 进度约每 200ms 更新一次，并在最终进度时强制上报。
- **verity 参数范围对齐 AOSP**：`--disable-verity` / `--disable-verification` 只对分区名
  包含 `vbmeta` 的分区生效；设备没有 vbmeta 分区时才回退改写 `boot`/`boot_a`/`boot_b`
  的内嵌 vbmeta。其它分区带这两个参数会忽略并给出警告。
- **不再复制整份镜像**：verity 补丁改为在发送过程中替换 flags 字节（4 字节），不再生成
  缓存目录里的完整镜像副本，也不修改源文件。
- 版本号 `0.0.16` / `10016`；v0.0.15 可直接覆盖升级。

## 同版本号后续更新（不更新版本号）

- 内置插件更新为 **天树刷机 v0.2.8（versionCode 10）**，包含更新源配置。
- 插件页安装入口从“+”改为“插件安装”按钮，点击后向上展开：
  - 从本地文件安装（原有方式）；
  - 从网络直链安装（新增，支持 http/https，下载 ZIP 后按普通插件包安装）。
- 版本号仍为 `0.0.16` / `10016`，签名不变，可直接覆盖安装。

## 验证

- `fastboot-kt` 单元测试 123 个通过（0 失败）。
- `app` 单元测试 162 个通过（0 失败）。
- 本机 Debug 与 Release 构建成功；Release APK 使用固定 release 签名（证书 SHA-256 `9654a44c10e516f83fc6b1374e1a9d8ed3cbc2627d44761235467739ad4cb1a7`）。
- GitHub Actions `CI Build` 与 `Release` 工作流均成功，已创建 [v0.0.16 Release](https://github.com/1248331222/Dioxamine/releases/tag/v0.0.16)。
- 真机验证待确认：9–10GB 文件刷写耗时/成功率、中途取消、vbmeta 分区 flags 修改。

## 文档

- [插件开发文档 v0.0.16 完整版](Dioxamine增强版插件开发文档-v0.0.16-完整版.md)
- [项目 README](../../README.md)
