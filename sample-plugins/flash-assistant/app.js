(function () {
    "use strict";

    var state = {
        appRoot: null,
        packagePath: null,
        info: null,
        extractedDir: null
    };

    var el = {
        grant: document.getElementById("grantBtn"),
        pick: document.getElementById("pickBtn"),
        inspect: document.getElementById("inspectBtn"),
        extract: document.getElementById("extractBtn"),
        flash: document.getElementById("flashBtn"),
        reboot: document.getElementById("rebootBtn"),
        storageState: document.getElementById("storageState"),
        packageState: document.getElementById("packageState"),
        imageList: document.getElementById("imageList"),
        log: document.getElementById("log")
    };

    function log(message) {
        var line = "[" + new Date().toLocaleTimeString() + "] " + message;
        el.log.textContent = line + "\n" + el.log.textContent;
    }

    function setBusy(busy) {
        [el.grant, el.pick, el.inspect, el.extract, el.flash, el.reboot].forEach(function (button) {
            button.disabled = busy || (button === el.inspect && !state.packagePath) ||
                (button === el.extract && !state.packagePath) ||
                (button === el.flash && !state.extractedDir) ||
                (button === el.reboot && !state.extractedDir);
        });
    }

    function renderImages() {
        el.imageList.textContent = "";
        if (!state.info) return;
        state.info.warnings.forEach(function (warning) {
            var node = document.createElement("div");
            node.className = "warn";
            node.textContent = "⚠ " + warning;
            el.imageList.appendChild(node);
        });
        state.info.images.forEach(function (image) {
            var row = document.createElement("div");
            row.className = "image-row";
            var name = document.createElement("span");
            name.textContent = image.entry + " · " + Math.round(image.size / 1024 / 1024) + " MB";
            var partition = document.createElement("span");
            partition.className = "tag";
            partition.textContent = image.partition || "未识别分区";
            row.appendChild(name);
            row.appendChild(partition);
            el.imageList.appendChild(row);
        });
    }

    async function refreshStorage() {
        var roots = await dioxamine.fs.roots();
        var appRoot = roots.roots.find(function (root) {
            return root.label === "App private files";
        }) || roots.roots[roots.roots.length - 1];
        state.appRoot = appRoot.path;
        el.storageState.textContent =
            (roots.allFilesAccess ? "全盘访问：已开启" : "全盘访问：未开启（可只用应用内目录）") +
            " · 工作目录：" + state.appRoot;
        return roots;
    }

    async function onGrant() {
        try {
            setBusy(true);
            var result = await dioxamine.fs.requestAccess();
            log("已打开系统授权页，返回后重新检查：" + (result.granted ? "已授权" : "待手动开启"));
            await refreshStorage();
        } catch (error) {
            log("授权失败：" + error.message);
        } finally {
            setBusy(false);
        }
    }

    async function onPick() {
        try {
            setBusy(true);
            var picked = await dioxamine.requestFilePicker("open");
            var dest = state.appRoot + "/flash-assistant/package.bin";
            await dioxamine.fs.mkdirs(state.appRoot + "/flash-assistant");
            var imported = await dioxamine.fs.importUri(picked.requestId, dest);
            state.packagePath = imported.path;
            state.info = null;
            state.extractedDir = null;
            el.packageState.textContent = "已选择：" + imported.path + "（" +
                Math.round(imported.bytes / 1024 / 1024) + " MB）";
            el.imageList.textContent = "";
            log("导入完成：" + imported.bytes + " 字节");
            setBusy(false);
        } catch (error) {
            log("选择失败：" + error.message);
            setBusy(false);
        }
    }

    async function onInspect() {
        try {
            setBusy(true);
            state.info = await dioxamine.archive.inspect(state.packagePath);
            el.packageState.textContent = "类型：" + state.info.packageType +
                " · 格式：" + state.info.format +
                (state.info.device ? " · 设备：" + state.info.device : "");
            renderImages();
            log("识别到 " + state.info.images.length + " 个镜像");
        } catch (error) {
            log("检查失败：" + error.message);
        } finally {
            setBusy(false);
        }
    }

    async function onExtract() {
        try {
            setBusy(true);
            var dest = state.appRoot + "/flash-assistant/extracted";
            var stats = await dioxamine.archive.extract(state.packagePath, dest, {
                overwrite: true,
                onProgress: function (progress) {
                    el.packageState.textContent = "解压中 " + progress.filesDone + " 个文件：" +
                        progress.currentEntry;
                }
            });
            state.extractedDir = stats.destDir;
            el.packageState.textContent = "解压完成：" + stats.files + " 个文件，" +
                Math.round(stats.bytes / 1024 / 1024) + " MB";
            log("解压完成：" + stats.destDir);
            setBusy(false);
        } catch (error) {
            log("解压失败：" + error.message);
            setBusy(false);
        }
    }

    async function onFlash() {
        if (!state.info || !state.extractedDir) return;
        var decision = await dioxamine.showDialog({
            title: "确认刷写",
            message: "将按识别到的分区逐个刷入，请确认设备已在 Fastboot 模式连接。",
            buttons: ["取消", "开始刷写"]
        });
        if (!decision || decision.buttonIndex !== 1) return;

        var flashed = 0;
        try {
            setBusy(true);
            for (var i = 0; i < state.info.images.length; i++) {
                var image = state.info.images[i];
                if (!image.partition) continue;
                el.packageState.textContent = "刷写 " + image.partition + " ...";
                await dioxamine.fastboot.flashFile(
                    image.partition,
                    state.extractedDir + "/" + image.entry,
                    function (progress) {
                        el.packageState.textContent =
                            "刷写 " + image.partition + " " + progress.percentage + "%";
                    }
                );
                flashed++;
                log("已刷入 " + image.partition);
            }
            log("完成，共刷入 " + flashed + " 个分区");
        } catch (error) {
            log("刷写失败：" + error.message);
        } finally {
            setBusy(false);
        }
    }

    async function onReboot() {
        try {
            await dioxamine.fastboot.reboot("system");
            log("已发送重启命令");
        } catch (error) {
            log("重启失败：" + error.message);
        }
    }

    el.grant.addEventListener("click", onGrant);
    el.pick.addEventListener("click", onPick);
    el.inspect.addEventListener("click", onInspect);
    el.extract.addEventListener("click", onExtract);
    el.flash.addEventListener("click", onFlash);
    el.reboot.addEventListener("click", onReboot);

    refreshStorage()
        .then(function () {
            log("插件已就绪");
            setBusy(false);
        })
        .catch(function (error) {
            log("初始化失败：" + error.message);
        });
})();
