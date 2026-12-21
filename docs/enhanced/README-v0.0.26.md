# 九头蛇（Dioxamine 增强版）v0.0.26（修复插件后台运行与页面残留）

包名：`io.github.rhythmcache.dioxamine.enhanced` · versionName `0.0.26` · versionCode `10026`
基于官方 v0.0.6 + 之前全部增强补丁，使用固定 release 签名。
APK SHA-256：`8ddf9ca7263f2094da9df15b60545c2b924cd74859fceff6e44496be8392959a`

## v0.0.26 变更

- **后台运行修复**：把工坊列表与插件 WebView 宿主拆开，宿主移到 `MainActivity` 根部。选择
  “后台运行”后切到 ADB、Scrcpy、Fastboot 或设置页，WebView 不再销毁；切回工坊点“继续”
  仍是原页面。
- **页面不再残留**：后台插件容器零尺寸，原生 WebView 设为 `INVISIBLE` 并清除焦点，不接收
  触摸、不处理返回键，普通界面保持可操作；只有前台插件才全屏显示。
- **三次返回恢复**：第一次弹「后台运行 / 退出插件 / 取消」，第二次提示“再按一次返回键强制
  退出”，第三次强制退出；弹窗打开时返回只关闭弹窗。
- 工坊列表只在工坊 tab 显示，启动默认 ADB 页不会被工坊内容覆盖。
- 版本号 `0.0.26` / `10026`；固定 release 签名不变，v0.0.23 可直接覆盖升级。

## 验证

- `fastboot-kt` 单元测试 124 个通过（0 失败）。
- `app` 单元测试 207 个通过（0 失败），新增宿主位置、后台 WebView 显隐、三次返回与宿主状态机测试。
- 本机 Debug 与 Release 构建成功；Release APK 使用固定 release 签名
  （证书 SHA-256 `9654a44c10e516f83fc6b1374e1a9d8ed3cbc2627d44761235467739ad4cb1a7`）。
- [v0.0.26 Release](https://github.com/1248331222/Dioxamine/releases/tag/v0.0.26)

## 文档

- [插件开发文档 v0.0.26 完整版](Dioxamine增强版插件开发文档-v0.0.26-完整版.md)
- [项目 README](../../README.md)
