# 九头蛇（Dioxamine 增强版）v0.0.18（原生 ZIP 打包与创意工坊）

包名：`io.github.rhythmcache.dioxamine.enhanced` · versionName `0.0.18` · versionCode `10018`
基于官方 v0.0.6 + 之前全部增强补丁，使用固定 release 签名。
APK SHA-256：`a835f394b10a36c3a2b6d06e79dc45710596aa6085ae00d92a2609090a500d48`

## v0.0.18 变更

- **原生 ZIP 打包**：新增 `dioxamine.archive.zipPack(sourceDir, destPath, options)`，
  由宿主用 `ZipOutputStream` 流式打包，支持 `store` / `deflate`、level 1–9、ZIP64、
  Unicode 文件名、递归目录、空文件/空目录和条目筛选。
- **进度回调**：复用 `window.__dioxamine_archive_task_progress` 与
  `archive.cancel()`，新增 `entry`、`entriesDone`、`entriesTotal` 字段；约 200ms
  节流，支持取消并清理 `.part` 临时文件。
- **安全与覆盖**：拒绝路径越界和输出位于源目录内；`overwrite:false` 且目标存在
  时抛 `OUTPUT_EXISTS`；符号链接跳过并写入 `warnings`；不修改源文件。
- **创意工坊**：底部 tab 使用原创“创意”矢量图标和“工坊”短标签，整体为
  **创意工坊**；页面标题、空状态、设置项、安装/更新/卸载/权限提示等用户可见
  文案同步更名，8 种界面语言一起更新。
- **兼容性**：内部 `Tab.PLUGINS`、`plugin.json`、权限 key、`dioxamine.*` API、
  插件运行器和历史文档保持不变；已有插件无需修改。
- 版本号 `0.0.18` / `10018`；固定 release 签名不变，v0.0.17 可直接覆盖升级。

## 验证

- `fastboot-kt` 单元测试 124 个通过（0 失败）。
- `app` 单元测试 186 个通过（0 失败），其中新增 zipPack 测试 6 个。
- 合成 ZIP 回读验证：Unicode、嵌套目录、空目录、空文件、store/deflate、
  CRC、路径安全、符号链接、覆盖和取消。
- 本机 Debug 与 Release 构建成功；Release APK 使用固定 release 签名
  （证书 SHA-256 `9654a44c10e516f83fc6b1374e1a9d8ed3cbc2627d44761235467739ad4cb1a7`）。
- [v0.0.18 Release](https://github.com/1248331222/Dioxamine/releases/tag/v0.0.18)

## 文档

- [创意工坊开发文档 v0.0.18 完整版](Dioxamine增强版插件开发文档-v0.0.18-完整版.md)
- [项目 README](../../README.md)
