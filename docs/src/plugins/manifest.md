# Manifest Specification (plugin.json)

Every Dioxamine plugin must include a valid `plugin.json` file at the root of its archive. The manifest declares metadata, required permissions, versioning, and display preferences.

## Example Manifest

```json
{
  "schemaVersion": 1,
  "id": "com.rhythmcache.dioxamine.terminal",
  "name": "Terminal",
  "description": "Interactive PTY terminal using xterm.js",
  "version": "1.0.1",
  "versionCode": 2,
  "author": "RhythmCache",
  "entry": "index.html",
  "icon": "icon.png",
  "minAppVersionCode": 1,
  "permissions": {
    "adb": [
      "shell"
    ]
  },
  "fullscreen": true,
  "homepage": "https://github.com/rhythmcache/dioxamine",
  "updateJson": "https://raw.githubusercontent.com/rhythmcache/dioxamine/main/update.json"
}
```

## Field Reference

| Field | Type | Required | Description |
| :--- | :--- | :--- | :--- |
| `schemaVersion` | `Integer` | **Yes** | Manifest format version. Must currently be `1`. |
| `id` | `String` | **Yes** | Unique reverse-DNS identifier (lowercase letters, numbers, dots, and underscores). Must contain at least one dot (for example, `com.example.myplugin`). |
| `name` | `String` | **Yes** | Human-readable title displayed in the plugin directory and header. Maximum 50 characters. |
| `description` | `String` | No | Short summary of plugin functionality. Maximum 200 characters. Default: `""`. |
| `version` | `String` | **Yes** | Human-readable version string (for example, `"1.0.0"` or `"2.1.0-beta"`). |
| `versionCode` | `Integer` | **Yes** | Incremental integer version used for upgrade detection. Must be greater than or equal to `1`. |
| `author` | `String` | No | Author or organization name. |
| `entry` | `String` | **Yes** | Relative path to the HTML entrypoint file (for example, `"index.html"` or `"ui/main.html"`). Path traversal (`..`) is forbidden. |
| `icon` | `String` | No | Relative path to the plugin icon image (PNG, WebP, JPG, or SVG). Default: `null`. |
| `minAppVersionCode` | `Integer` | No | Minimum Dioxamine app `versionCode` required to execute this plugin (e.g. `10004`). Default: `1`. |
| `permissions` | `Object` | No | Declared permission groups. Supported subkeys: `adb` (list of ADB permissions) and `common` (list of general permissions, e.g. `"network"`). Default: `{}`. |
| `fullscreen` | `Boolean` | No | If `true`, hides the Dioxamine top bar on launch to provide an edge-to-edge full-screen display. Default: `false`. |
| `interceptBackButton` | `Boolean` | No | If `true`, intercepts Android Back button/gesture on plugin launch and forwards events to JavaScript. Default: `false`. |
| `interceptVolumeButtons` | `Boolean` | No | If `true`, intercepts hardware Volume buttons on plugin launch and forwards events to JavaScript. Default: `false`. |
| `homepage` | `String` | No | Web URL pointing to the plugin repository, source code, or documentation. |
| `updateJson` | `String` | No | Update metadata source: HTTP/HTTPS URL, `file://` URI, absolute local path, or `content://` URI. Used by the plugin list and by `dioxamine.plugin.*` self-update. |

## Validation Rules

When installing or loading a plugin, Dioxamine strictly enforces the following validation checks:

1. **ID Format**:
   - Must match the regular expression `^[a-z0-9]+(\.[a-z0-9_]+)+$`.
   - Uppercase characters, spaces, and leading/trailing dots will cause installation to fail.
2. **Path Sanitization**:
   - `entry` and `icon` paths must point inside the plugin directory.
   - Any path containing `..` or leading slashes will be rejected.
3. **Permission Structure and Whitelist**:
   - `permissions` must be an object with subkeys (legacy flat arrays are rejected).
   - ADB permissions in `permissions.adb` must only be: `shell`, `push`, `pull`, `install`, `forward`, `reverse`.
   - Common host permissions in `permissions.common` must only be: `network` (or `internet`).
   - Fastboot permissions in `permissions.fastboot` must only be: `fastboot` (or `access`).
   - Unknown permissions or permissions placed in the wrong subkey will fail manifest validation with an explicit error.
4. **App Version Compatibility**:
   - If `minAppVersionCode` exceeds the running Dioxamine application version, installation will be blocked with a compatibility notice.
5. **Update URL Validation**:
   - If `updateJson` is specified, it must be an `http://`, `https://`, `file://`, or `content://` source, or an absolute local path. Other schemes (for example `ftp://` or `intent:`) and blank values fail validation.

## Plugin Update Format (updateJson)

When `updateJson` is declared in `plugin.json`, Dioxamine queries the provided source whenever the user enters the Plugins tab. If the remote `versionCode` is greater than the currently installed plugin `versionCode`, an **Update** option is displayed directly on the plugin tile. Plugins can also call `dioxamine.plugin.checkUpdate()` / `installUpdate()` from their own UI (requires the `network` permission).

### Remote JSON Structure

```json
{
  "id": "io.github.rhythmcache.dioxamine.xtermterminal",
  "version": "1.0.2",
  "versionCode": 3,
  "download": "https://github.com/dioxamine-plugins/xtermterminal/releases/download/v1.0.2/xtermterminal-1.0.2.zip",
  "changelog": "https://raw.githubusercontent.com/dioxamine-plugins/xtermterminal/main/CHANGELOG.md",
  "sha256": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
}
```

| Field | Type | Required | Description |
| :--- | :--- | :--- | :--- |
| `id` | `String` | **Yes** | Must match the plugin `id`. |
| `version` | `String` | **Yes** | Human-readable version string of the update. |
| `versionCode` | `Integer` | **Yes** | Integer version code. Must be greater than the installed `versionCode` to trigger an update. |
| `download` | `String` | **Yes** | Plugin zip source: HTTP/HTTPS URL, `file://`, `content://`, absolute local path, or a relative path resolved against the update JSON source. |
| `changelog` | `String` | No | Optional HTTP or HTTPS URL pointing to release notes or changelog. |
| `sha256` | `String` | No | Optional SHA-256 of the zip (64 lowercase hex characters). Verified by the host after download when present. |
