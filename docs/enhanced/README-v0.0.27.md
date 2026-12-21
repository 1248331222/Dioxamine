# 九头蛇（Dioxamine 增强版）v0.0.27（整屏覆盖 + 单弹窗返回 + 多后台）

包名：`io.github.rhythmcache.dioxamine.enhanced` · versionName `0.0.27` · versionCode `10027`
基于官方 v0.0.6 + 之前全部增强补丁，使用固定 release 签名。
APK SHA-256：`2f8c6b6bcd1c02f4ba602d3de1e1860e45e87e583ab971248a460ea094192760`

## v0.0.27 变更

- **前台插件整屏覆盖**：去掉状态栏/导航栏内边距，前台插件以不透明 surface 铺满整个窗口，
  底层 ADB/工坊内容不再透出或可点；`fullscreen` 标志进一步隐藏系统栏。
- **取消三次强退**：回到第一次返回即弹「后台运行 / 退出插件 / 取消」；取消=误触留在插件页
  并转发返回事件；删除第二次提示与第三次强退及对应文案。
- **多插件后台运行**：按插件 ID 管理多个存活 WebView；打开新插件时旧前台自动转后台；工坊
  顶部逐个列出后台插件，可继续/退出；卸载只清理对应实例；后台 ≥3 个时提示占用。
- 版本号 `0.0.27` / `10027`；固定 release 签名不变，v0.0.26 可直接覆盖升级。

## 验证

- `fastboot-kt` 单元测试 124 个通过（0 失败）。
- `app` 单元测试 207 个通过（0 失败），更新宿主状态机（多后台/单弹窗）与结构测试。
- 本机 Debug 与 Release 构建成功；Release APK 使用固定 release 签名
  （证书 SHA-256 `9654a44c10e516f83fc6b1374e1a9d8ed3cbc2627d44761235467739ad4cb1a7`）。
- [v0.0.27 Release](https://github.com/1248331222/Dioxamine/releases/tag/v0.0.27)

## 文档

- [插件开发文档 v0.0.27 完整版](Dioxamine增强版插件开发文档-v0.0.27-完整版.md)
- [项目 README](../../README.md)
