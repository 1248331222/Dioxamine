# Plugin Self-Update (`dioxamine.plugin`)

Plugins can check for and install updates of **themselves** from their own UI.
Requires the `network` permission (`permissions.common: ["network"]`), because the
host performs the update metadata fetch and package download.

> Only the currently running plugin can be updated. There is no API to update,
> install or uninstall other plugins.

## Update sources

An update source can be any of:

- `http://` or `https://` URL
- `file://` URI
- an absolute local path such as `/sdcard/Download/update.json`
- `content://` URI

`checkUpdate()` / `installUpdate()` use the plugin manifest's `updateJson` by
default. The plugin may also pass `source` explicitly:

```javascript
await dioxamine.plugin.checkUpdate({
    source: "/sdcard/1/1d/天树刷机/update.json"
});
```

An explicit `source` overrides `updateJson` for that call. The host still
requires the update JSON `id` and the downloaded zip's manifest `id` to match
the current plugin, and requires a newer `versionCode`.

## `dioxamine.plugin.getInfo()`

```javascript
const info = await dioxamine.plugin.getInfo();
// { id, name, version, versionCode, hasUpdateJson, updateJson? }
```

## `dioxamine.plugin.checkUpdate(options?)`

```javascript
const result = await dioxamine.plugin.checkUpdate();
// {
//   available: true,
//   currentVersion: "0.2.3",
//   currentVersionCode: 5,
//   latest: {
//     id: "io.github.tianshu.flash",
//     version: "0.2.5",
//     versionCode: 7,
//     download: "https://.../plugin.zip",
//     changelog: "https://...",   // optional
//     sha256: "..."               // optional
//   }
// }
```

When no newer version exists:

```javascript
// { available: false, currentVersion: "0.2.5", currentVersionCode: 7 }
```

`options.source` (or `options.url`) optionally overrides the manifest
`updateJson` for this check.

## `dioxamine.plugin.installUpdate(options?)`

Downloads, verifies and installs a newer version of the current plugin.

```javascript
const result = await dioxamine.plugin.installUpdate({
    source: "/sdcard/1/1d/天树刷机/update.json", // optional override
    onProgress: p => {
        // p.phase: checking | downloading | verifying | confirming | installing
        // p.current, p.total: bytes for the downloading phase
        console.log(p.phase, p.current, p.total);
    }
});
// { updated: true, version: "0.2.5", versionCode: 7, restartRequired: true }
```

The host:

1. Fetches and validates the update metadata (`id` must match, `versionCode`
   must be greater).
2. Downloads the zip to the app cache (optional `sha256` verification).
3. Reads `plugin.json` from the zip and validates the package `id`/`versionCode`.
4. Shows a native confirmation dialog with the current version, new version,
   download address and newly added permissions. **The update is never installed
   without this confirmation.**
5. Replaces the plugin files using the normal installer (path traversal checks,
   500 MB / 5000 entry limits, backup-and-swap, no downgrade).
6. Returns the result and closes the plugin page. Reopen the plugin to load the
   new version; the running WebView is not hot-swapped.

If the user declines, `installUpdate()` rejects with `CANCELLED`.

## `dioxamine.plugin.cancelUpdate()`

Requests cancellation of an in-progress update (download phase). Returns
`{ cancelled: true }` when a job was active. Cancellation during the final
install step is best-effort; an already installed package is not rolled back.

## Capability detection

```javascript
const caps = await dioxamine.getHostCapabilities();
if (caps.plugin && caps.plugin.selfUpdate) {
    // use dioxamine.plugin.*
}
```

`caps.plugin` reports `getInfo`, `selfUpdate`, `updateProgress`, `cancelUpdate`
and the supported `updateSources` (`http`, `https`, `file`, `content`, `path`).

## Error codes

| Code | Meaning |
| --- | --- |
| `PERMISSION_DENIED` | `network` permission was not declared or not granted |
| `PLUGIN_NOT_INSTALLED` | The host cannot read the current plugin manifest |
| `NO_UPDATE_SOURCE` | No manifest `updateJson` and no `source` option |
| `INVALID_SOURCE` | Unsupported source scheme or malformed path |
| `UPDATE_CHECK_FAILED` | Update JSON could not be fetched or parsed |
| `UPDATE_ID_MISMATCH` | Metadata or package id does not match the current plugin |
| `DOWNLOAD_FAILED` | Package download failed |
| `CHECKSUM_MISMATCH` | Downloaded package does not match `sha256` |
| `INVALID_UPDATE_PACKAGE` | Zip has no valid `plugin.json` or entry files |
| `NO_UPDATE` | Installed version is already the same or newer |
| `VERSION_CHANGED` | Plugin version changed while awaiting confirmation |
| `INSTALL_FAILED` | The installer rejected or failed to replace files |
| `UPDATE_IN_PROGRESS` | Another self-update is already running |
| `CANCELLED` | User declined or the update was cancelled |

## Update JSON format

```json
{
  "id": "io.github.tianshu.flash",
  "version": "0.2.5",
  "versionCode": 7,
  "download": "plugin.zip",
  "sha256": "2d4f83cdb849852ae54b9074e2ac80a276d974490b3e303ac4f2ba3d8e5af8eb",
  "changelog": "https://example.com/CHANGELOG.md"
}
```

- `download` may be an absolute http/https/file/content source, an absolute
  local path, or a relative path resolved against the update JSON source.
- `sha256` is optional. If present, it must be 64 lowercase hex characters.
- `changelog` is optional and only http/https links are returned.
