# 线刷助手（示例插件）

演示 Dioxamine 新增的三组插件能力：

- `dioxamine.fs`：把用户选择的线刷包导入应用目录，读写真实路径
- `dioxamine.archive`：识别线刷包类型与分区，带进度解压
- `dioxamine.fastboot.flashFile`：解压后按本机路径直接刷写，不再逐个选择文件

## 安装

1. 把本目录压缩成 `flash-assistant.zip`（`plugin.json` 位于压缩包根目录）。
2. 在 Dioxamine 的「插件」页选择从 ZIP 安装。
3. 打开插件，按页面顺序操作：开启存储访问 → 选择线刷包 → 检查 → 解压 → 刷入。

刷写前必须先在 App 中把目标机连接到 Fastboot。刷机有风险，请先确认机型、
分区表和解锁状态。
