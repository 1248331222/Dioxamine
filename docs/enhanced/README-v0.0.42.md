# Dioxamine 增强版 v0.0.42 发布说明

- 版本：versionName `0.0.42` · versionCode `10042`
- 主题：Shell 多窗口管理页、本地 PTY Shell 与 adb 命令桥

## 变更

- ADB → ADB Shell 页面改为 Shell 窗口管理页：每张卡片代表一个独立会话，显示前台运行、后台运行、启动中、已停止和错误状态，支持新建、打开、最小化、关闭、重命名。
- 新增本地 PTY Shell：无需连接设备，直接使用 `/system/bin/sh`，支持退格、回车、方向键和全屏终端程序。
- 应用内全屏窗口：窗口带最小化、关闭按钮，只有一个窗口时自动打开；窗口切换不会销毁会话。
- 新增 `ShellSessionService` 前台服务，切到后台或切换页面时保持 shell 会话运行。
- 本地 Shell 支持 `adb` 命令桥：`devices`、`get-state`、`wait-for-device`、`shell`（含交互式）、`exec-out`、`logcat`、`push`、`pull`、`install`、`uninstall`、`reboot`、`root/unroot`、`remount`、`tcpip`、`forward`、`reverse` 等。
- 修复终端输入法兼容：补充 `deleteSurroundingTextInCodePoints`、`performEditorAction`、`sendKeyEvent` 处理，保留有界 Editable 影子缓冲，解决讯飞等输入法退格/回车失效。

## 兼容性

- 固定 release 签名不变，v0.0.41 可直接覆盖升级。
- 本地 Shell 运行身份为应用 uid，不是 `shell` 或 root；设备相关操作由 adb 命令桥执行。
- 本地 Shell 中的 `adb` 默认使用当前选中设备，也支持 `-s <serial>`。
