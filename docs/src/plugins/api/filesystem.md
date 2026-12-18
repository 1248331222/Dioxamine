# Filesystem and Full Storage (dioxamine.fs)

The `fs` namespace gives plugins direct access to the host phone filesystem
instead of the SAF document picker. It is the building block for file managers,
log exporters, package caches, and flash-package workflows.

**Required permission**: `"storage"` under `"common"`.

## Enabling Shared Storage

Every plugin can always read and write the app sandbox (private files, cache and
app-specific external directories). To touch the rest of the phone
(`/sdcard`, SD cards, `Download`, `DCIM`, ...), the user must additionally grant
Android's **All files access** permission:

```javascript
const roots = await dioxamine.fs.roots();
console.log(roots.allFilesAccess); // false until the user grants access

if (!roots.allFilesAccess) {
    await dioxamine.fs.requestAccess(); // opens the system settings screen
}
```

`requestAccess()` opens the app-specific "All files access" page on Android 11+,
or the app details page on older versions. The user must flip the switch there;
the plugin can re-check with `roots()` when it resumes.

## API Reference

All methods return a Promise that resolves with a JSON object. Paths must be
absolute. Relative paths, `..` escapes and paths outside the allowed roots are
rejected with a `SecurityException`.

| Method | Description | Returns |
| :--- | :--- | :--- |
| `roots()` | List known storage roots and permission state. | `{ allFilesAccess, storageDeclared, roots: [{ path, label, kind, readable, writable }] }` |
| `requestAccess()` | Open the system screen for All files access. | `{ granted, openedSettings }` |
| `stat(path)` | Inspect a file or directory. | `{ exists, entry: { name, path, isDirectory, isFile, size, lastModified, readable, writable } }` |
| `exists(path)` | Convenience boolean check. | `boolean` |
| `list(path)` | List a directory, directories first (max 5000 entries). | `{ path, count, entries: [...] }` |
| `readText(path, maxBytes)` | Read UTF-8 text (default limit 1 MB, hard cap 4 MB). | `{ text, size, truncated }` |
| `writeText(path, text, options)` | Write or append text. `options.append` defaults to `false`. | `{ path, size }` |
| `readFile(path, options)` | Read a whole file into a `Uint8Array`, chunked internally (4 MB chunks). | `Uint8Array` |
| `writeFile(path, data, options)` | Write a `Uint8Array`/`ArrayBuffer`/string in 8 MB chunks. `options.append` defaults to `false`. | `{ path, size }` |
| `mkdirs(path)` | Create a directory and its parents. | `{ path, created, isDirectory }` |
| `delete(path, recursive)` | Delete a file, or a whole directory when `recursive` is true. | `{ deleted, path }` |
| `rename(source, dest)` | Move/rename inside the same filesystem. | `{ renamed, path }` |
| `copy(source, dest, options)` | Copy a file. `options.overwrite` defaults to `true`. | `{ path, bytes }` |
| `importUri(safRequestId, destPath)` | Copy a document chosen with `requestFilePicker('open')` to a real path. | `{ path, bytes }` |
| `exportUri(sourcePath, safRequestId)` | Copy a real file to a document created with `requestFilePicker('create')`. | `{ bytes, name }` |

Large files never have to pass through JavaScript: use `http.download()` to
fetch into a path, `archive.extract()` to unpack into a directory, and
`fastboot.flashFile()` to stream an image from a path.

## Examples

### Saving a log to Download

```javascript
await dioxamine.fs.writeText(
    "/sdcard/Download/dioxamine-plugin.log",
    "hello from a plugin\n",
    { append: true }
);
```

### Importing a picked document, then exporting a result

```javascript
// Import
const picked = await dioxamine.requestFilePicker("open");
const dest = "/sdcard/Download/imported.bin";
const result = await dioxamine.fs.importUri(picked.requestId, dest);
console.log("imported", result.bytes, "bytes");

// Export
const target = await dioxamine.requestFilePicker("create");
await dioxamine.fs.exportUri(dest, target.requestId);
```

### Listing the Download folder

```javascript
const listing = await dioxamine.fs.list("/sdcard/Download");
listing.entries.forEach(function (entry) {
    console.log(entry.isDirectory ? "[dir]" : entry.size, entry.name);
});
```

## Security Notes

- The plugin permission dialog explicitly warns the user before granting
  storage access; the policy can be revoked per plugin in Settings.
- Paths are canonicalised before the containment check, so symlink tricks and
  `..` segments cannot escape into other apps' private data.
- The app sandbox is always writable; wiping plugin data removes those files.
