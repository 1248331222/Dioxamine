(function() {
    if (window.__dioxamine_bridge_ready) return;

    window.__dioxamine_callbacks = {};
    window.__dioxamine_progress = {};

    window.__dioxamine_resolve = function(id, result) {
        if (window.__dioxamine_callbacks[id]) {
            window.__dioxamine_callbacks[id].resolve(result);
            delete window.__dioxamine_callbacks[id];
            delete window.__dioxamine_progress[id];
        }
    };

    window.__dioxamine_reject = function(id, error) {
        if (window.__dioxamine_callbacks[id]) {
            var message = String(error == null ? "Unknown bridge error" : error);
            var err = new Error(message);
            var match = /^\[([A-Z0-9_]+)\]\s*([\s\S]*)$/.exec(message);
            if (match) {
                err.code = match[1];
                err.message = match[2] || match[1];
                err.detail = message;
            }
            window.__dioxamine_callbacks[id].reject(err);
            delete window.__dioxamine_callbacks[id];
            delete window.__dioxamine_progress[id];
            delete window.__dioxamine_fastboot_output[id];
        }
    };

    function callNative(method, ...args) {
        return new Promise(function(resolve, reject) {
            var id = 'cb_' + Math.random().toString(36).slice(2) + Date.now();
            window.__dioxamine_callbacks[id] = { resolve: resolve, reject: reject };
            if (window.DioxamineNative && typeof window.DioxamineNative[method] === 'function') {
                window.DioxamineNative[method].apply(window.DioxamineNative, args.concat([id]));
            } else {
                reject(new Error("DioxamineNative interface unavailable or method '" + method + "' not found"));
                delete window.__dioxamine_callbacks[id];
            }
        });
    }

    function callNativeWithProgress(method, args, onProgress) {
        return new Promise(function(resolve, reject) {
            var id = 'cb_' + Math.random().toString(36).slice(2) + Date.now();
            window.__dioxamine_callbacks[id] = { resolve: resolve, reject: reject };
            if (typeof onProgress === 'function') {
                window.__dioxamine_progress[id] = onProgress;
            }
            if (window.DioxamineNative && typeof window.DioxamineNative[method] === 'function') {
                window.DioxamineNative[method].apply(window.DioxamineNative, args.concat([id]));
            } else {
                delete window.__dioxamine_callbacks[id];
                delete window.__dioxamine_progress[id];
                reject(new Error("DioxamineNative interface unavailable or method '" + method + "' not found"));
            }
        });
    }

    window.__dioxamine_archive_progress = function(id, filesDone, bytesOut, currentEntry) {
        var listener = window.__dioxamine_progress[id];
        if (listener) listener({ filesDone: filesDone, bytesOut: bytesOut, currentEntry: currentEntry });
    };

    window.__dioxamine_archive_task_progress = function(id, payloadJson) {
        var listener = window.__dioxamine_progress[id];
        if (!listener) return;
        try {
            var payload = typeof payloadJson === 'string' ? JSON.parse(payloadJson) : payloadJson;
            listener(payload);
        } catch (e) {}
    };

    window.__dioxamine_download_progress = function(id, downloaded, total) {
        var listener = window.__dioxamine_progress[id];
        if (listener) listener({ downloaded: downloaded, total: total });
    };

    window.__dioxamine_plugin_update_progress = function(id, phase, current, total) {
        var listener = window.__dioxamine_progress[id];
        if (listener) listener({ phase: phase, current: current, total: total });
    };

    function _bytesToBase64(bytes) {
        var chunk = 0x8000;
        var out = '';
        for (var i = 0; i < bytes.length; i += chunk) {
            out += String.fromCharCode.apply(null, bytes.subarray(i, i + chunk));
        }
        return btoa(out);
    }

    function _base64ToBytes(b64) {
        var bin = atob(b64 || '');
        var out = new Uint8Array(bin.length);
        for (var i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
        return out;
    }

    window.__dioxamine_shell_listeners = {};

    window.__dioxamine_shell_data = function(sessionId, base64Chunk) {
        var listeners = window.__dioxamine_shell_listeners[sessionId];
        if (listeners && listeners.onData) listeners.onData(base64Chunk);
    };

    window.__dioxamine_shell_closed = function(sessionId, errorMessage) {
        var listeners = window.__dioxamine_shell_listeners[sessionId];
        if (listeners && listeners.onClose) listeners.onClose(errorMessage || null);
        delete window.__dioxamine_shell_listeners[sessionId];
    };

    window.__dioxamine_theme_listener = null;
    window.__dioxamine_language_listener = null;
    window.__dioxamine_back_listener = null;
    window.__dioxamine_volume_listener = null;
    window.__dioxamine_button_listener = null;

    window.__dioxamine_on_back_button = function() {
        var event = {
            button: 'back',
            direction: 'back',
            action: 'down',
            key: 'GoBack',
            keyCode: 4,
            repeatCount: 0
        };
        if (typeof window.__dioxamine_back_listener === 'function') {
            try {
                window.__dioxamine_back_listener(event);
            } catch (e) {
                console.error('Error in onBackButton listener:', e);
            }
        }
        if (typeof window.__dioxamine_button_listener === 'function') {
            try {
                window.__dioxamine_button_listener(event);
            } catch (e) {
                console.error('Error in onButton listener:', e);
            }
        }
        try {
            window.dispatchEvent(new CustomEvent('dioxamine-back-button', { detail: event }));
            window.dispatchEvent(new CustomEvent('dioxamine-button', { detail: event }));
        } catch (e) {}
    };

    window.__dioxamine_on_volume_button = function(button, action, keyCode, repeatCount) {
        var direction = button === 'volume_up' ? 'up' : (button === 'volume_down' ? 'down' : 'mute');
        var key = button === 'volume_up' ? 'VolumeUp' : (button === 'volume_down' ? 'VolumeDown' : 'VolumeMute');
        var event = {
            button: button,
            direction: direction,
            action: action,
            key: key,
            keyCode: keyCode,
            repeatCount: repeatCount || 0
        };
        if (typeof window.__dioxamine_volume_listener === 'function') {
            try {
                window.__dioxamine_volume_listener(event);
            } catch (e) {
                console.error('Error in onVolumeButton listener:', e);
            }
        }
        if (typeof window.__dioxamine_button_listener === 'function') {
            try {
                window.__dioxamine_button_listener(event);
            } catch (e) {
                console.error('Error in onButton listener:', e);
            }
        }
        try {
            window.dispatchEvent(new CustomEvent('dioxamine-volume-button', { detail: event }));
            window.dispatchEvent(new CustomEvent('dioxamine-button', { detail: event }));
        } catch (e) {}
    };

    var adb = {
        getActiveDevice: function() { return callNative('getActiveDevice'); },
        shellExec: function(cmd) { return callNative('shellExec', cmd); },
        openInteractiveShell: function() {
            return callNative('openInteractiveShell').then(function(result) {
                var sessionId = result.sessionId;
                window.__dioxamine_shell_listeners[sessionId] = {};
                return {
                    sessionId: sessionId,
                    onData: function(fn) { window.__dioxamine_shell_listeners[sessionId].onData = fn; },
                    onClose: function(fn) { window.__dioxamine_shell_listeners[sessionId].onClose = fn; },
                    write: function(base64Data) { return callNative('writeInteractiveShell', sessionId, base64Data); },
                    resize: function(cols, rows) { return callNative('resizeInteractiveShell', sessionId, Number(cols), Number(rows)); },
                    close: function() { return callNative('closeInteractiveShell', sessionId); }
                };
            });
        },
        pull: function(remotePath, safRequestId) { return callNative('pull', remotePath, safRequestId); },
        push: function(localSafRequestId, remotePath) { return callNative('push', localSafRequestId, remotePath); },
        forwardAdd: function(local, remote) { return callNative('forwardAdd', local, remote); },
        reverseAdd: function(remote, local) { return callNative('reverseAdd', remote, local); },
        forwardRemove: function(local) { return callNative('forwardRemove', local); },
        reverseRemove: function(remote) { return callNative('reverseRemove', remote); },
        listDevices: function() { return callNative('adbListDevices'); },
        selectDevice: function(id) { return callNative('adbSelectDevice', String(id)); },
        connectTcp: function(host, port) {
            return callNative('adbConnectTcp', String(host), port || 0);
        },
        disconnect: function(id) { return callNative('adbDisconnect', id || ''); },
        waitForDevice: function(timeoutMs, target) {
            return callNative('adbWaitForDevice', typeof timeoutMs === 'number' ? timeoutMs : 30000, target || '');
        }
    };



    var wireless = {
        status: function() {
            return callNative('wirelessStatus');
        },
        discoverPorts: function(options) {
            options = options || {};
            var timeoutMs = typeof options.timeoutMs === 'number' ? options.timeoutMs : 3000;
            var includeConnect = options.includeConnect !== false;
            return callNative('wirelessDiscoverPorts', timeoutMs, includeConnect);
        },
        discoverPairing: function(options) {
            options = options || {};
            if (options.includeConnect === undefined) options = Object.assign({}, options, { includeConnect: false });
            return wireless.discoverPorts(options);
        },
        startSession: function(options) {
            options = options || {};
            var host = options.host || '';
            var port = typeof options.port === 'number' ? options.port : 0;
            var autoConnect = options.autoConnect !== false;
            var timeoutMs = typeof options.timeoutMs === 'number' ? options.timeoutMs : 120000;
            return callNative('wirelessStartSession', host, port, autoConnect, timeoutMs);
        },
        submitCode: function(sessionId, code, port) {
            return callNative('wirelessSubmitCode', sessionId || '', String(code || ''), typeof port === 'number' ? port : 0);
        },
        submitPort: function(port) {
            return callNative('wirelessSubmitPort', Number(port));
        },
        getSession: function(sessionId) {
            return callNative('wirelessGetSession', sessionId || '');
        },
        waitSession: function(sessionId, options) {
            options = options || {};
            var timeoutMs = typeof options.timeoutMs === 'number' ? options.timeoutMs : 120000;
            return callNative('wirelessWaitSession', sessionId || '', timeoutMs);
        },
        cancelSession: function(sessionId) {
            return callNative('wirelessCancelSession', sessionId || '');
        },
        pair: function(options) {
            options = options || {};
            var host = options.host || '127.0.0.1';
            var port = typeof options.port === 'number' ? options.port : 0;
            var code = String(options.code || '');
            var timeoutMs = typeof options.timeoutMs === 'number' ? options.timeoutMs : 15000;
            return callNative('wirelessPair', String(host), port, code, timeoutMs);
        },
        connect: function(options) {
            options = options || {};
            var host = options.host || '127.0.0.1';
            var port = typeof options.port === 'number' ? options.port : 0;
            var timeoutMs = typeof options.timeoutMs === 'number' ? options.timeoutMs : 30000;
            return callNative('wirelessConnect', String(host), port, timeoutMs);
        },
        disconnect: function(id) {
            return callNative('wirelessDisconnect', id || '');
        },
        openSettings: function() {
            return callNative('wirelessOpenSettings');
        },
        requestPermissions: function(options) {
            options = options || {};
            var notification = options.notification !== false;
            var timeoutMs = typeof options.timeoutMs === 'number' ? options.timeoutMs : 60000;
            return callNative('wirelessRequestPermissions', notification, timeoutMs);
        }
    };

    window.__dioxamine_fastboot_progress = {};
    window.__dioxamine_fastboot_output = {};

    window.__dioxamine_on_fastboot_output = function(opId, text) {
        var fn = window.__dioxamine_fastboot_output[opId];
        if (fn) fn(text || '');
    };

    window.__dioxamine_on_fastboot_progress = function(opId, current, total, percentage, status) {
        var fn = window.__dioxamine_fastboot_progress[opId];
        if (fn) fn({ current: current, total: total, percentage: percentage, status: status || '' });
    };

    window.__dioxamine_on_fastboot_info = function(opId, info) {
        var fn = window.__dioxamine_fastboot_progress[opId];
        if (fn) fn({ current: 0, total: 0, percentage: 0, status: info || '' });
    };

    var fastboot = {
        getActiveDevice: function() {
            return callNative('fastbootGetActiveDevice');
        },
        getVariable: function(name) {
            return callNative('fastbootGetVariable', name).then(function(res) {
                return res.value;
            });
        },
        getVar: function(name) {
            return this.getVariable(name);
        },
        getAllVariables: function() {
            return callNative('fastbootGetAllVariables');
        },
        getAllVars: function() {
            return this.getAllVariables();
        },
        rawCommand: function(command) {
            return callNative('fastbootRawCommand', command);
        },
        erase: function(partition) {
            return this.rawCommand('erase:' + partition);
        },
        setActiveSlot: function(slot) {
            return this.rawCommand('set_active:' + slot);
        },
        continueBoot: function() {
            return this.rawCommand('continue');
        },
        shutdown: function() {
            return this.rawCommand('shutdown');
        },
        setLockMode: function(mode) {
            return this.rawCommand('flashing ' + mode);
        },
        reboot: function(target) {
            return callNative('fastbootReboot', target || 'system');
        },
        flash: function(partition, safRequestId, onProgress) {
            var opId = 'fb_' + Math.random().toString(36).slice(2) + Date.now();
            if (typeof onProgress === 'function') {
                window.__dioxamine_fastboot_progress[opId] = onProgress;
            }
            return callNative('fastbootFlash', partition, safRequestId, opId).finally(function() {
                delete window.__dioxamine_fastboot_progress[opId];
            });
        },
        flashFile: function(partition, path, onProgress, options) {
            if (options && typeof options === 'object') {
                return this._runOp(
                    'fastbootFlashFileOptions',
                    [partition, path, JSON.stringify(options)],
                    { onProgress: onProgress }
                );
            }
            return this._runOp('fastbootFlashFile', [partition, path], { onProgress: onProgress });
        },
        bootFile: function(path, onProgress, options) {
            if (options && typeof options === 'object') {
                return this._runOp(
                    'fastbootBootFileOptions',
                    [path, JSON.stringify(options)],
                    { onProgress: onProgress }
                );
            }
            return this._runOp('fastbootBootFile', [path], { onProgress: onProgress });
        },
        boot: function(safRequestId, onProgress) {
            var opId = 'fb_' + Math.random().toString(36).slice(2) + Date.now();
            if (typeof onProgress === 'function') {
                window.__dioxamine_fastboot_progress[opId] = onProgress;
            }
            return callNative('fastbootBoot', safRequestId, opId).finally(function() {
                delete window.__dioxamine_fastboot_progress[opId];
            });
        },
        stage: function(safRequestId, onProgress) {
            var opId = 'fb_' + Math.random().toString(36).slice(2) + Date.now();
            if (typeof onProgress === 'function') {
                window.__dioxamine_fastboot_progress[opId] = onProgress;
            }
            return callNative('fastbootStage', safRequestId, opId).finally(function() {
                delete window.__dioxamine_fastboot_progress[opId];
            });
        },
        stageData: function(dataBase64, onProgress) {
            var opId = 'fb_' + Math.random().toString(36).slice(2) + Date.now();
            if (typeof onProgress === 'function') {
                window.__dioxamine_fastboot_progress[opId] = onProgress;
            }
            return callNative('fastbootStageData', dataBase64, opId).finally(function() {
                delete window.__dioxamine_fastboot_progress[opId];
            });
        },
        _runOp: function(method, args, callbacks) {
            callbacks = callbacks || {};
            var opId = 'fb_' + Math.random().toString(36).slice(2) + Date.now();
            if (typeof callbacks.onProgress === 'function') {
                window.__dioxamine_fastboot_progress[opId] = callbacks.onProgress;
            }
            if (typeof callbacks.onOutput === 'function') {
                window.__dioxamine_fastboot_output[opId] = callbacks.onOutput;
            }
            return callNative(method, ...args, opId).finally(function() {
                delete window.__dioxamine_fastboot_progress[opId];
                delete window.__dioxamine_fastboot_output[opId];
            });
        },
        exec: function(argv, options) {
            options = options || {};
            var payload = (typeof argv === 'string') ? argv : JSON.stringify(argv || []);
            var nativeOptions = {
                dryRun: !!options.dryRun,
                chunkSize: options.chunkSize || 0
            };
            return this._runOp(
                'fastbootExec',
                [payload, JSON.stringify(nativeOptions)],
                { onProgress: options.onProgress, onOutput: options.onOutput }
            );
        },
        cancel: function() { return callNative('fastbootCancel'); },
        stageFile: function(path, onProgress) {
            return this._runOp('fastbootStageFile', [path], { onProgress: onProgress });
        },
        fetch: function(partition, destPath, onProgress) {
            return this._runOp('fastbootFetch', [partition, destPath || ''], { onProgress: onProgress });
        },
        listDevices: function() { return callNative('fastbootListDevices'); },
        selectDevice: function(id) { return callNative('fastbootSelectDevice', String(id)); },
        connectTcp: function(host, port) {
            return callNative('fastbootConnectTcp', String(host), port || 0);
        },
        disconnect: function(id) { return callNative('fastbootDisconnect', id || ''); },
        waitForDevice: function(timeoutMs, target) {
            return callNative('fastbootWaitForDevice', typeof timeoutMs === 'number' ? timeoutMs : 30000, target || '');
        }
    };

    var tempFile = {
        create: function() {
            return callNative('requestTempFile').then(function(res) {
                var token = (res && typeof res === 'object' && res.token) ? res.token : res;
                var cursor = 0;

                return {
                    write: function(base64Chunk) {
                        if (typeof base64Chunk !== 'string') {
                            return Promise.reject(new Error("base64Chunk must be a string"));
                        }
                        return callNative('writeTempFileChunk', token, base64Chunk);
                    },
                    read: function(offset, length) {
                        var off = typeof offset === 'number' ? offset : 0;
                        var len = typeof length === 'number' ? length : 0;
                        return callNative('readTempFileChunk', token, off, len).then(function(res) {
                            if (res && typeof res === 'object' && res.data !== undefined) {
                                return res.data;
                            }
                            return typeof res === 'string' ? res : '';
                        });
                    },
                    size: function() {
                        return callNative('getTempFileSize', token).then(function(res) {
                            var s = (res && typeof res === 'object' && res.size !== undefined) ? res.size : res;
                            return Number(s);
                        });
                    },
                    delete: function() {
                        return callNative('deleteTempFile', token);
                    },
                    seek: function(pos) {
                        var p = typeof pos === 'number' ? pos : 0;
                        cursor = p < 0 ? 0 : p;
                    },
                    tell: function() {
                        return cursor;
                    },
                    readNext: function(length) {
                        var self = this;
                        var currentPos = cursor;
                        return self.read(currentPos, length).then(function(b64) {
                            var decodedLength = 0;
                            if (b64 && typeof b64 === 'string') {
                                try {
                                    decodedLength = atob(b64).length;
                                } catch (e) {
                                    decodedLength = 0;
                                }
                            }
                            cursor = currentPos + decodedLength;
                            return b64;
                        });
                    }
                };
            });
        }
    };

    adb.wireless = wireless;

    window.dioxamine = {
        adb: adb,
        fastboot: fastboot,
        tempFile: tempFile,
        plugin: {
            getInfo: function() {
                return callNative('pluginGetInfo');
            },
            checkUpdate: function(options) {
                options = options || {};
                var payload = {};
                var source = options.source || options.url;
                if (source) payload.source = String(source);
                return callNative('pluginCheckUpdate', JSON.stringify(payload));
            },
            installUpdate: function(options) {
                options = options || {};
                var payload = {};
                var source = options.source || options.url;
                if (source) payload.source = String(source);
                return callNativeWithProgress('pluginInstallUpdate', [JSON.stringify(payload)], options.onProgress);
            },
            cancelUpdate: function() {
                return callNative('pluginCancelUpdate');
            }
        },
        fs: {
            roots: function() { return callNative('fsGetRoots'); },
            requestAccess: function() { return callNative('requestStorageAccess'); },
            stat: function(path) { return callNative('fsStat', path); },
            list: function(path) { return callNative('fsList', path); },
            exists: function(path) {
                return callNative('fsStat', path).then(function(res) { return !!res.exists; });
            },
            readText: function(path, maxBytes) {
                return callNative('fsReadText', path, typeof maxBytes === 'number' ? maxBytes : 1048576);
            },
            writeText: function(path, text, options) {
                options = options || {};
                return callNative('fsWriteText', path, String(text), !!options.append);
            },
            readFile: function(path, options) {
                options = options || {};
                var chunkSize = options.chunkSize || 4194304;
                var offset = options.offset || 0;
                var parts = [];
                function step() {
                    return callNative('fsReadFile', path, offset, chunkSize).then(function(res) {
                        if (res.bytesRead > 0) parts.push(_base64ToBytes(res.base64));
                        offset = res.offset + res.bytesRead;
                        if (!res.eof) return step();
                        var total = 0;
                        parts.forEach(function(part) { total += part.length; });
                        var result = new Uint8Array(total);
                        var position = 0;
                        parts.forEach(function(part) {
                            result.set(part, position);
                            position += part.length;
                        });
                        return result;
                    });
                }
                return step();
            },
            writeFile: function(path, data, options) {
                options = options || {};
                var append = !!options.append;
                var bytes;
                if (typeof data === 'string') {
                    bytes = new TextEncoder().encode(data);
                } else if (data instanceof ArrayBuffer) {
                    bytes = new Uint8Array(data);
                } else {
                    bytes = data || new Uint8Array(0);
                }
                if (bytes.length === 0) {
                    return callNative('fsWriteFile', path, '', append);
                }
                var chunkSize = 8 * 1024 * 1024;
                var offset = 0;
                function step() {
                    var end = Math.min(offset + chunkSize, bytes.length);
                    var chunk = bytes.subarray(offset, end);
                    var isFirst = offset === 0;
                    return callNative('fsWriteFile', path, _bytesToBase64(chunk), append || !isFirst).then(function(res) {
                        offset = end;
                        if (offset < bytes.length) return step();
                        return res;
                    });
                }
                return step();
            },
            mkdirs: function(path) { return callNative('fsMkdirs', path); },
            delete: function(path, recursive) { return callNative('fsDelete', path, !!recursive); },
            rename: function(sourcePath, destPath) { return callNative('fsRename', sourcePath, destPath); },
            copy: function(sourcePath, destPath, options) {
                return callNative('fsCopy', sourcePath, destPath, !(options && options.overwrite === false));
            },
            importUri: function(safRequestId, destPath) {
                return callNative('fsImportUri', safRequestId, destPath);
            },
            exportUri: function(sourcePath, safRequestId) {
                return callNative('fsExportUri', sourcePath, safRequestId);
            }
        },
        archive: {
            detect: function(path) { return callNative('archiveDetect', path); },
            list: function(path) { return callNative('archiveList', path); },
            inspect: function(path) { return callNative('archiveInspectFlashPackage', path); },
            extract: function(path, destPath, options) {
                options = options || {};
                var payload = {
                    entries: options.entries || [],
                    overwrite: options.overwrite !== false
                };
                return callNativeWithProgress(
                    'archiveExtract',
                    [path, destPath, JSON.stringify(payload)],
                    options.onProgress
                );
            },
            payloadInspect: function(path, options) {
                options = options || {};
                return callNative('archivePayloadInspect', path, JSON.stringify(options));
            },
            payloadExtract: function(path, destPath, options) {
                options = options || {};
                var payload = {
                    partitions: options.partitions || [],
                    overwrite: options.overwrite !== false,
                    verify: options.verify !== false,
                    threads: options.threads == null ? 0 : options.threads
                };
                if (options.taskId != null && options.taskId !== '') payload.taskId = options.taskId;
                return callNativeWithProgress(
                    'archivePayloadExtract',
                    [path, destPath, JSON.stringify(payload)],
                    options.onProgress
                );
            },
            superPack: function(options) {
                options = options || {};
                var payload = {
                    outputPath: options.outputPath,
                    superSize: options.superSize,
                    slot: options.slot || 'a',
                    groupMaxA: options.groupMaxA,
                    groupMaxB: options.groupMaxB,
                    metadataMaxSize: options.metadataMaxSize == null ? 65536 : options.metadataMaxSize,
                    metadataSlotCount: options.metadataSlotCount == null ? 3 : options.metadataSlotCount,
                    logicalBlockSize: options.logicalBlockSize == null ? 4096 : options.logicalBlockSize,
                    headerVersion: options.headerVersion || '10.2',
                    virtualAb: options.virtualAb !== false,
                    sparse: options.sparse !== false,
                    verify: options.verify !== false,
                    overwrite: options.overwrite !== false,
                    images: options.images || []
                };
                if (options.taskId != null && options.taskId !== '') payload.taskId = options.taskId;
                return callNativeWithProgress(
                    'archiveSuperPack',
                    [JSON.stringify(payload)],
                    options.onProgress
                );
            },
            payloadToSuper: function(options) {
                options = options || {};
                var payload = {
                    otaPath: options.otaPath || options.path,
                    destDir: options.destDir,
                    outputPath: options.outputPath,
                    superSize: options.superSize,
                    slot: options.slot || 'a',
                    groupMaxA: options.groupMaxA,
                    groupMaxB: options.groupMaxB,
                    metadataMaxSize: options.metadataMaxSize == null ? 65536 : options.metadataMaxSize,
                    metadataSlotCount: options.metadataSlotCount == null ? 3 : options.metadataSlotCount,
                    logicalBlockSize: options.logicalBlockSize == null ? 4096 : options.logicalBlockSize,
                    headerVersion: options.headerVersion || '10.2',
                    virtualAb: options.virtualAb !== false,
                    sparse: options.sparse !== false,
                    verify: options.verify !== false,
                    overwrite: options.overwrite !== false,
                    threads: options.threads == null ? 0 : options.threads,
                    logicalPartitions: options.logicalPartitions || []
                };
                if (options.physicalPartitions != null) payload.physicalPartitions = options.physicalPartitions;
                if (options.taskId != null && options.taskId !== '') payload.taskId = options.taskId;
                return callNativeWithProgress(
                    'archivePayloadToSuper',
                    [JSON.stringify(payload)],
                    options.onProgress
                );
            },
            cancel: function(taskId) {
                return callNative('archiveCancel', taskId || '');
            },
            zipPack: function(sourceDir, destPath, options) {
                options = options || {};
                var payload = {
                    entries: options.entries || [],
                    compression: options.compression || 'deflate',
                    level: options.level == null ? 1 : options.level,
                    overwrite: options.overwrite !== false,
                    threads: options.threads == null ? 0 : options.threads
                };
                if (options.taskId != null && options.taskId !== '') payload.taskId = options.taskId;
                return callNativeWithProgress(
                    'archiveZipPack',
                    [sourceDir, destPath, JSON.stringify(payload)],
                    options.onProgress
                );
            }
        },
        requestFilePicker: function(mode) { return callNative('requestFilePicker', mode); },
        utf8ToBase64: function(str) { return btoa(unescape(encodeURIComponent(str))); },
        base64ToUtf8: function(b64) { return decodeURIComponent(escape(atob(b64))); },
        onThemeChange: function(fn) { window.__dioxamine_theme_listener = fn; },
        getTheme: function() {
            return {
                isDark: document.documentElement.getAttribute('data-dioxamine-theme') === 'dark'
            };
        },
        onLanguageChange: function(fn) { window.__dioxamine_language_listener = fn; },
        getLanguage: function() {
            if (window.DioxamineNative && typeof window.DioxamineNative.getLanguage === 'function') {
                try {
                    return JSON.parse(window.DioxamineNative.getLanguage());
                } catch (e) {}
            }
            if (window.__dioxamine_locale_info) {
                return window.__dioxamine_locale_info;
            }
            var tag = (document.documentElement && (document.documentElement.getAttribute('data-dioxamine-lang') || document.documentElement.getAttribute('lang'))) || 'en';
            return {
                language: tag.split('-')[0].toLowerCase(),
                languageTag: tag,
                isRtl: document.documentElement ? document.documentElement.getAttribute('dir') === 'rtl' : false,
                displayName: tag
            };
        },
        getLocale: function() {
            return this.getLanguage();
        },
        getLanguageAsync: function() {
            return callNative('getLanguageAsync');
        },
        getLocaleAsync: function() {
            return this.getLanguageAsync();
        },
        getAppVersion: function() {
            if (window.DioxamineNative && typeof window.DioxamineNative.getAppVersion === 'function') {
                try {
                    return JSON.parse(window.DioxamineNative.getAppVersion());
                } catch (e) {}
            }
            return {
                versionName: "unknown",
                versionCode: 0,
                version: "unknown",
                appName: "Dioxamine",
                applicationId: "io.github.rhythmcache.dioxamine.enhanced"
            };
        },
        getVersion: function() {
            return this.getAppVersion();
        },
        getAppVersionAsync: function() {
            return callNative('getAppVersionAsync');
        },
        getHostCapabilities: function() {
            return callNative('getHostCapabilities');
        },
        getVersionAsync: function() {
            return this.getAppVersionAsync();
        },
        showToast: function(message, duration) {
            if (window.DioxamineNative && typeof window.DioxamineNative.showToast === 'function') {
                window.DioxamineNative.showToast(message || '', duration || 'short');
            }
        },
        showDialog: function(options) {
            options = options || {};
            return callNative('showDialog', JSON.stringify({
                title: options.title || '',
                message: options.message || '',
                buttons: options.buttons || ['OK']
            }));
        },
        setFullScreen: function(enable) {
            if (window.DioxamineNative && typeof window.DioxamineNative.setFullScreen === 'function') {
                window.DioxamineNative.setFullScreen(Boolean(enable));
            }
        },
        fullScreen: function(enable) {
            this.setFullScreen(enable);
        },
        exitPlugin: function() {
            if (window.DioxamineNative && typeof window.DioxamineNative.exitPlugin === 'function') {
                window.DioxamineNative.exitPlugin();
            }
        },
        closePlugin: function() {
            this.exitPlugin();
        },
        setInterceptBackButton: function(enable) {
            if (window.DioxamineNative && typeof window.DioxamineNative.setInterceptBackButton === 'function') {
                window.DioxamineNative.setInterceptBackButton(Boolean(enable));
            }
        },
        isInterceptingBackButton: function() {
            if (window.DioxamineNative && typeof window.DioxamineNative.isInterceptingBackButton === 'function') {
                return window.DioxamineNative.isInterceptingBackButton();
            }
            return false;
        },
        onBackButton: function(fn) {
            window.__dioxamine_back_listener = fn;
            if (typeof fn === 'function') {
                this.setInterceptBackButton(true);
            } else if (fn === null || fn === false) {
                this.setInterceptBackButton(false);
            }
        },
        defaultBack: function() {
            if (window.DioxamineNative && typeof window.DioxamineNative.defaultBack === 'function') {
                window.DioxamineNative.defaultBack();
            }
        },
        setInterceptVolumeButtons: function(enable) {
            if (window.DioxamineNative && typeof window.DioxamineNative.setInterceptVolumeButtons === 'function') {
                window.DioxamineNative.setInterceptVolumeButtons(Boolean(enable));
            }
        },
        isInterceptingVolumeButtons: function() {
            if (window.DioxamineNative && typeof window.DioxamineNative.isInterceptingVolumeButtons === 'function') {
                return window.DioxamineNative.isInterceptingVolumeButtons();
            }
            return false;
        },
        onVolumeButton: function(fn) {
            window.__dioxamine_volume_listener = fn;
            if (typeof fn === 'function') {
                this.setInterceptVolumeButtons(true);
            } else if (fn === null || fn === false) {
                this.setInterceptVolumeButtons(false);
            }
        },
        onButton: function(fn) {
            window.__dioxamine_button_listener = fn;
            if (typeof fn === 'function') {
                this.setInterceptBackButton(true);
                this.setInterceptVolumeButtons(true);
            } else if (fn === null || fn === false) {
                this.setInterceptBackButton(false);
                this.setInterceptVolumeButtons(false);
            }
        },
        setInterceptButtons: function(options) {
            options = options || {};
            if (options.back !== undefined) this.setInterceptBackButton(Boolean(options.back));
            if (options.volume !== undefined) this.setInterceptVolumeButtons(Boolean(options.volume));
        },
        getInterceptStatusAsync: function() {
            var self = this;
            return Promise.resolve().then(function() {
                return {
                    back: self.isInterceptingBackButton(),
                    volume: self.isInterceptingVolumeButtons()
                };
            });
        },
        interceptBack: function(enable) { this.setInterceptBackButton(enable); },
        interceptVolume: function(enable) { this.setInterceptVolumeButtons(enable); },
        isInterceptingBack: function() { return this.isInterceptingBackButton(); },
        isInterceptingVolume: function() { return this.isInterceptingVolumeButtons(); },
        buttons: {
            setInterceptBackButton: function(enable) { window.dioxamine.setInterceptBackButton(enable); },
            setInterceptVolumeButtons: function(enable) { window.dioxamine.setInterceptVolumeButtons(enable); },
            setInterceptBack: function(enable) { window.dioxamine.setInterceptBackButton(enable); },
            setInterceptVolume: function(enable) { window.dioxamine.setInterceptVolumeButtons(enable); },
            interceptBack: function(enable) { window.dioxamine.setInterceptBackButton(enable); },
            interceptVolume: function(enable) { window.dioxamine.setInterceptVolumeButtons(enable); },
            setIntercept: function(options) { window.dioxamine.setInterceptButtons(options); },
            isInterceptingBackButton: function() { return window.dioxamine.isInterceptingBackButton(); },
            isInterceptingVolumeButtons: function() { return window.dioxamine.isInterceptingVolumeButtons(); },
            isInterceptingBack: function() { return window.dioxamine.isInterceptingBackButton(); },
            isInterceptingVolume: function() { return window.dioxamine.isInterceptingVolumeButtons(); },
            getStatusAsync: function() { return window.dioxamine.getInterceptStatusAsync(); },
            onBackButton: function(fn) { window.dioxamine.onBackButton(fn); },
            onVolumeButton: function(fn) { window.dioxamine.onVolumeButton(fn); },
            onButton: function(fn) { window.dioxamine.onButton(fn); },
            defaultBack: function() { window.dioxamine.defaultBack(); }
        },
        openBrowser: function(url) {
            if (!url || typeof url !== 'string') {
                return Promise.reject(new Error("URL must be a non-empty string"));
            }
            var trimmed = url.trim();
            if (trimmed.length > 2048) {
                return Promise.reject(new Error("URL exceeds maximum length of 2048 characters"));
            }
            var lower = trimmed.toLowerCase();
            if (!lower.startsWith('http://') && !lower.startsWith('https://')) {
                return Promise.reject(new Error("Unsupported URL scheme: Only http:// and https:// URLs are allowed"));
            }
            return callNative('openBrowser', trimmed);
        },
        openUrl: function(url) {
            return this.openBrowser(url);
        },
        vibrate: function(durationMs) {
            if (window.DioxamineNative && typeof window.DioxamineNative.vibrate === 'function') {
                window.DioxamineNative.vibrate(typeof durationMs === 'number' ? durationMs : 50);
            }
        },
        haptics: {
            impact: function(style) {
                var type = style === 'heavy' ? 'heavy_click' : (style === 'light' ? 'tick' : 'click');
                if (window.DioxamineNative && typeof window.DioxamineNative.performHaptic === 'function') {
                    window.DioxamineNative.performHaptic(type);
                }
            },
            notification: function(type) {
                if (window.DioxamineNative && typeof window.DioxamineNative.performHaptic === 'function') {
                    if (type === 'error') {
                        window.DioxamineNative.performHaptic('double_click');
                    } else if (type === 'warning') {
                        window.DioxamineNative.performHaptic('heavy_click');
                    } else {
                        window.DioxamineNative.performHaptic('click');
                    }
                }
            },
            selection: function() {
                if (window.DioxamineNative && typeof window.DioxamineNative.performHaptic === 'function') {
                    window.DioxamineNative.performHaptic('tick');
                }
            },
            cancel: function() {
                if (window.DioxamineNative && typeof window.DioxamineNative.cancelVibration === 'function') {
                    window.DioxamineNative.cancelVibration();
                }
            }
        },
        log: {
            v: function(tag, msg) { if (window.DioxamineNative && window.DioxamineNative.logMessage) window.DioxamineNative.logMessage('V', tag, String(msg)); },
            d: function(tag, msg) { if (window.DioxamineNative && window.DioxamineNative.logMessage) window.DioxamineNative.logMessage('D', tag, String(msg)); },
            i: function(tag, msg) { if (window.DioxamineNative && window.DioxamineNative.logMessage) window.DioxamineNative.logMessage('I', tag, String(msg)); },
            w: function(tag, msg) { if (window.DioxamineNative && window.DioxamineNative.logMessage) window.DioxamineNative.logMessage('W', tag, String(msg)); },
            e: function(tag, msg) { if (window.DioxamineNative && window.DioxamineNative.logMessage) window.DioxamineNative.logMessage('E', tag, String(msg)); },
            log: function(msg) { this.d('Plugin', msg); }
        },
        http: {
            fetch: function(url, options) {
                if (!url || typeof url !== 'string') {
                    return Promise.reject(new Error("URL must be a non-empty string"));
                }
                var trimmed = url.trim().toLowerCase();
                if (!trimmed.startsWith('http://') && !trimmed.startsWith('https://')) {
                    return Promise.reject(new Error("Unsupported URL scheme. Only http:// and https:// URLs are allowed."));
                }
                options = options || {};
                var payload = {
                    url: url,
                    method: options.method || 'GET',
                    headers: options.headers || {},
                    body: options.body != null ? String(options.body) : null,
                    timeoutMs: typeof options.timeoutMs === 'number' ? options.timeoutMs : 15000
                };
                if (options.responseType === 'base64') payload.encoding = 'base64';
                return callNative('httpRequest', JSON.stringify(payload)).then(function(res) {
                    return {
                        status: res.status,
                        statusText: res.statusText || (res.status >= 200 && res.status < 300 ? 'OK' : 'Error'),
                        headers: res.headers || {},
                        data: res.data || '',
                        encoding: res.encoding || 'text',
                        text: function() { return Promise.resolve(res.data || ''); },
                        arrayBuffer: function() {
                            if (res.encoding !== 'base64') {
                                return Promise.reject(new Error("Response is not binary; pass { responseType: 'base64' }"));
                            }
                            var bytes = _base64ToBytes(res.data || '');
                            return Promise.resolve(bytes.buffer);
                        },
                        json: function() {
                            return new Promise(function(resolve, reject) {
                                try {
                                    resolve(JSON.parse(res.data || ''));
                                } catch (e) {
                                    reject(e);
                                }
                            });
                        }
                    };
                });
            },
            download: function(url, destPath, options) {
                options = options || {};
                if (!url || typeof url !== 'string') {
                    return Promise.reject(new Error("URL must be a non-empty string"));
                }
                var trimmed = url.trim().toLowerCase();
                if (!trimmed.startsWith('http://') && !trimmed.startsWith('https://')) {
                    return Promise.reject(new Error("Unsupported URL scheme. Only http:// and https:// URLs are allowed."));
                }
                if (!destPath || typeof destPath !== 'string') {
                    return Promise.reject(new Error("destPath must be a non-empty absolute path"));
                }
                var payload = {
                    url: url,
                    destPath: destPath,
                    method: options.method || 'GET',
                    headers: options.headers || {},
                    timeoutMs: typeof options.timeoutMs === 'number' ? options.timeoutMs : 30000,
                    overwrite: options.overwrite !== false
                };
                return callNativeWithProgress('httpDownload', [JSON.stringify(payload)], options.onProgress);
            }
        }
    };

    var _formatConsoleArgs = function(args) {
        return args.map(function(a) {
            if (typeof a === 'object') {
                try { return JSON.stringify(a); } catch(e) { return String(a); }
            }
            return String(a);
        }).join(' ');
    };

    var _consoleLog = console.log;
    var _consoleWarn = console.warn;
    var _consoleError = console.error;
    var _consoleInfo = console.info;
    var _consoleDebug = console.debug;

    console.log = function(...args) {
        window.dioxamine.log.i('Console', _formatConsoleArgs(args));
        if (_consoleLog) _consoleLog.apply(console, args);
    };
    console.warn = function(...args) {
        window.dioxamine.log.w('Console', _formatConsoleArgs(args));
        if (_consoleWarn) _consoleWarn.apply(console, args);
    };
    console.error = function(...args) {
        window.dioxamine.log.e('Console', _formatConsoleArgs(args));
        if (_consoleError) _consoleError.apply(console, args);
    };
    console.info = function(...args) {
        window.dioxamine.log.i('Console', _formatConsoleArgs(args));
        if (_consoleInfo) _consoleInfo.apply(console, args);
    };
    console.debug = function(...args) {
        window.dioxamine.log.d('Console', _formatConsoleArgs(args));
        if (_consoleDebug) _consoleDebug.apply(console, args);
    };

    try {
        Object.defineProperty(window.dioxamine, 'appVersion', {
            get: function() { return window.dioxamine.getAppVersion(); },
            enumerable: true,
            configurable: true
        });
    } catch (e) {}

    window.__dioxamine_bridge_ready = true;
    window.dispatchEvent(new Event('dioxamine-bridge-ready'));
})();

/*
 * dioxamine.ui — optional interface styles for plugins (v0.0.30).
 *
 * Nothing here runs or is inserted until a plugin calls it. A plugin that does not use
 * dioxamine.ui gets exactly the page it wrote. The styles reuse the theme colour variables
 * the host already provides (--dioxamine-*), so they follow light / dark and the accent.
 */
(function () {
    var STYLE_ID = 'dioxamine-ui-styles';
    var glassOn = function () {
        try {
            return !!(window.DioxamineNative && window.DioxamineNative.isLiquidGlassEnabled &&
                window.DioxamineNative.isLiquidGlassEnabled());
        } catch (e) { return false; }
    };

    var CSS = [
        '.dx-card{background:var(--dioxamine-surface-variant,#fff);border:1px solid rgba(255,255,255,.85);',
        'border-radius:20px;box-shadow:0 2px 10px rgba(0,0,0,.10);overflow:hidden;position:relative}',
        '.dx-card::before{content:"";position:absolute;left:0;right:0;top:0;height:45%;pointer-events:none;',
        'background:linear-gradient(var(--dioxamine-surface,#fff),transparent);opacity:.5}',
        '[data-dioxamine-theme="dark"] .dx-card{border-color:rgba(255,255,255,.12);box-shadow:0 2px 12px rgba(0,0,0,.55)}',
        '[data-dioxamine-theme="dark"] .dx-card::before{background:linear-gradient(rgba(255,255,255,.10),transparent);opacity:1}',
        '.dx-glass.dx-card{backdrop-filter:blur(14px);-webkit-backdrop-filter:blur(14px);',
        'background:color-mix(in srgb,var(--dioxamine-surface,#fff) 55%,transparent)}',
        '.dx-btn{display:inline-flex;align-items:center;justify-content:center;gap:6px;border:0;cursor:pointer;',
        'font:inherit;border-radius:999px;padding:10px 20px;background:var(--dioxamine-primary,#1a73e8);',
        'color:var(--dioxamine-on-primary,#fff);transition:transform .15s ease,filter .15s ease}',
        '.dx-btn:active{transform:scale(.96)}',
        '.dx-btn.dx-tonal{background:var(--dioxamine-primary-container,#d3e3fd);color:var(--dioxamine-on-primary-container,#0b3d91)}',
        '.dx-btn.dx-glass{background:rgba(255,255,255,.55);color:var(--dioxamine-on-surface,#111);',
        'backdrop-filter:blur(14px);-webkit-backdrop-filter:blur(14px);border:1px solid rgba(255,255,255,.9)}',
        '[data-dioxamine-theme="dark"] .dx-btn.dx-glass{background:rgba(40,42,48,.6);color:var(--dioxamine-on-surface,#eee);',
        'border-color:rgba(255,255,255,.14)}',
        '.dx-tabbar{position:relative;display:flex;align-items:stretch;width:100%;height:64px;padding:4px;',
        'border-radius:999px;background:var(--dioxamine-surface-container-high,#e6e7ea);',
        'user-select:none;-webkit-user-select:none;touch-action:none}',
        '.dx-tabbar.dx-glass{backdrop-filter:blur(14px);-webkit-backdrop-filter:blur(14px);',
        'background:color-mix(in srgb,var(--dioxamine-surface-container-high,#e6e7ea) 60%,transparent)}',
        '.dx-tabbar .dx-droplet{position:absolute;top:7px;bottom:7px;border-radius:999px;',
        'background:var(--dioxamine-primary,#1a73e8);opacity:.22;pointer-events:none;',
        'transition:left .32s cubic-bezier(.2,.8,.2,1),width .32s cubic-bezier(.2,.8,.2,1)}',
        '.dx-tab{flex:1 1 0;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:3px;',
        'background:none;border:0;padding:0;font:inherit;color:var(--dioxamine-on-surface,#111);cursor:pointer}',
        '.dx-tab.dx-active{color:var(--dioxamine-primary,#1a73e8)}',
        '.dx-tab .dx-tab-icon{width:24px;height:24px;display:flex;align-items:center;justify-content:center}',
        '.dx-switch{position:relative;width:52px;height:32px;border-radius:999px;border:0;padding:0;cursor:pointer;',
        'background:var(--dioxamine-surface-variant,#ccc);transition:background .2s ease}',
        '.dx-switch::after{content:"";position:absolute;top:4px;left:4px;width:24px;height:24px;border-radius:50%;',
        'background:#fff;box-shadow:0 1px 3px rgba(0,0,0,.3);transition:left .2s ease}',
        '.dx-switch[aria-checked="true"]{background:var(--dioxamine-primary,#1a73e8)}',
        '.dx-switch[aria-checked="true"]::after{left:24px}'
    ].join('');

    function ensureStyles() {
        if (document.getElementById(STYLE_ID)) return;
        var style = document.createElement('style');
        style.id = STYLE_ID;
        style.textContent = CSS;
        (document.head || document.documentElement).appendChild(style);
    }
    function setGlass(el, on) { el.classList.toggle('dx-glass', !!on); }

    var ui = {};

    /** { isDark, liquidGlass, colors } — colours are CSS strings taken from the theme variables. */
    ui.getTheme = function () {
        var cs = getComputedStyle(document.documentElement);
        var v = function (name) { return cs.getPropertyValue('--dioxamine-' + name).trim(); };
        return {
            isDark: document.documentElement.getAttribute('data-dioxamine-theme') === 'dark',
            liquidGlass: glassOn(),
            colors: {
                accent: v('primary'), onAccent: v('on-primary'),
                accentContainer: v('primary-container'), onAccentContainer: v('on-primary-container'),
                background: v('background'), text: v('on-background'),
                surface: v('surface'), surfaceVariant: v('surface-variant'),
                cardBackground: v('surface-container-low'), outline: v('outline-variant'),
                error: v('error')
            }
        };
    };

    /** The stylesheet as a string, for plugins that want to write their own markup or tweak it. */
    ui.stylesheet = function () { return CSS; };

    /**
     * Applies one of the app's looks to an element the plugin already has.
     *   kind: 'card' | 'button' | 'tabbar' | 'switch'
     * For 'tabbar' the element's direct children are used as the tabs and a controller is
     * returned: { setIndex(i), getIndex(), destroy() }.
     */
    ui.apply = function (element, kind, options) {
        ensureStyles();
        options = options || {};
        var glass = options.glass !== false && glassOn();
        if (kind === 'card') {
            element.classList.add('dx-card');
            setGlass(element, glass);
            return element;
        }
        if (kind === 'button') {
            element.classList.add('dx-btn');
            var variant = options.variant || 'filled';
            if (variant === 'tonal') element.classList.add('dx-tonal');
            if (variant === 'glass') { element.classList.add('dx-glass'); }
            return element;
        }
        if (kind === 'switch') {
            element.classList.add('dx-switch');
            element.setAttribute('role', 'switch');
            var on = !!options.checked;
            element.setAttribute('aria-checked', on ? 'true' : 'false');
            element.addEventListener('click', function () {
                on = !on;
                element.setAttribute('aria-checked', on ? 'true' : 'false');
                if (options.onChange) options.onChange(on);
            });
            return element;
        }
        if (kind === 'tabbar') {
            var bar = element;
            bar.classList.add('dx-tabbar');
            setGlass(bar, glass);
            var droplet = document.createElement('div');
            droplet.className = 'dx-droplet';
            bar.insertBefore(droplet, bar.firstChild);
            var tabs = Array.prototype.filter.call(bar.children, function (c) { return c !== droplet; });
            var index = Math.max(0, Math.min(options.index || 0, tabs.length - 1));
            tabs.forEach(function (t, i) { t.classList.add('dx-tab'); });
            function layout() {
                if (!tabs.length) return;
                var barRect = bar.getBoundingClientRect();
                var r = tabs[index].getBoundingClientRect();
                droplet.style.left = (r.left - barRect.left + 6) + 'px';
                droplet.style.width = Math.max(0, r.width - 12) + 'px';
            }
            function setIndex(i, notify) {
                index = Math.max(0, Math.min(i, tabs.length - 1));
                tabs.forEach(function (t, k) { t.classList.toggle('dx-active', k === index); });
                layout();
                if (notify !== false && options.onSelect) options.onSelect(index);
            }
            tabs.forEach(function (t, i) { t.addEventListener('click', function () { setIndex(i); }); });
            setIndex(index, false);
            window.addEventListener('resize', layout);
            return {
                setIndex: function (i) { setIndex(i, false); },
                getIndex: function () { return index; },
                destroy: function () {
                    window.removeEventListener('resize', layout);
                    if (droplet.parentNode) droplet.parentNode.removeChild(droplet);
                    bar.classList.remove('dx-tabbar', 'dx-glass');
                    tabs.forEach(function (t) { t.classList.remove('dx-tab', 'dx-active'); });
                }
            };
        }
        return element;
    };

    /**
     * Builds a tab bar like the app's. Use it, or use apply(el, 'tabbar') on your own markup.
     *   dioxamine.ui.createTabBar({ tabs: [{ id, label, icon }], onSelect(id) }) -> { element, setIndex }
     * `icon`, if given, is inserted as HTML (for example an SVG string).
     */
    ui.createTabBar = function (spec) {
        spec = spec || {};
        var bar = document.createElement('div');
        var ids = [];
        (spec.tabs || []).forEach(function (t) {
            ids.push(t.id);
            var b = document.createElement('button');
            b.type = 'button';
            if (t.icon) {
                var ic = document.createElement('span');
                ic.className = 'dx-tab-icon';
                ic.innerHTML = t.icon;
                b.appendChild(ic);
            }
            var label = document.createElement('span');
            label.textContent = t.label || '';
            b.appendChild(label);
            bar.appendChild(b);
        });
        var ctrl = ui.apply(bar, 'tabbar', {
            index: spec.index || 0,
            onSelect: function (i) { if (spec.onSelect) spec.onSelect(ids[i], i); }
        });
        return { element: bar, setIndex: ctrl.setIndex, getIndex: ctrl.getIndex, destroy: ctrl.destroy };
    };

    if (typeof window.dioxamine === 'undefined') window.dioxamine = {};
    window.dioxamine.ui = ui;
})();
