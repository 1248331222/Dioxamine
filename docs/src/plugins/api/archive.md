# Archive Extraction and Flash Packages (dioxamine.archive)

`dioxamine.archive` unpacks factory images ("线刷包") and inspects their layout
without any external binary. It runs entirely on the host phone.

**Required permission**: `"archive"` under `"common"`. Extracting to or reading
from shared storage outside the app sandbox additionally requires `"storage"`
and the All files access grant.

## Supported Formats

| Format | Detection | Notes |
| :--- | :--- | :--- |
| ZIP | `PK\x03\x04` magic | Google `image-*.zip`, Xiaomi fastboot ROMs, OTA zips |
| TAR | `ustar` magic or valid checksum | Plain tar archives |
| TAR.GZ / TGZ | GZIP magic + tar header | Google factory images |
| TAR.MD5 | `.tar.md5` file name | Samsung Odin packages (trailing digest ignored) |
| GZIP | `1f 8b` magic, single stream | Compressed single images such as `super.img.gz` |

7z, RAR and XZ are not supported yet.

## API Reference

| Method | Description | Returns |
| :--- | :--- | :--- |
| `detect(path)` | Identify the container format. | `{ format, label, supported }` |
| `list(path)` | Index entries without extracting (up to 20 000 entries). | `{ format, count, entries: [{ name, size, isDirectory }] }` |
| `extract(path, destPath, options)` | Extract all or selected entries. `options.entries` filters by exact entry name, `options.overwrite` defaults to `true`, `options.onProgress` receives progress. | `{ format, destDir, files, directories, skipped, bytes }` |
| `inspect(path)` | Recognise flash-package layout and partition names. | `{ format, packageType, device, images, scripts, nestedArchives, warnings }` |

`inspect()` recognises `google_factory`, `xiaomi_fastboot`, `mtk_scatter`,
`qualcomm_rawprogram`, `odin_tar` and `generic` packages, and guesses partitions
from image file names (`boot`, `init_boot`, `recovery`, `super`, `vbmeta`,
`modem`, ...).

## Extracting a Package

```javascript
const info = await dioxamine.archive.inspect("/sdcard/Download/rom.tgz");
console.log(info.packageType, info.images.length, "images");

const dest = "/sdcard/Download/rom-extracted";
const stats = await dioxamine.archive.extract(
    "/sdcard/Download/rom.tgz",
    dest,
    {
        overwrite: true,
        onProgress: function (p) {
            console.log(p.filesDone, "files ->", p.currentEntry);
        }
    }
);
console.log(stats.files, "files", stats.bytes, "bytes");
```

## Flashing the Extracted Images

`fastboot.flashFile()` streams an image straight from the host filesystem, so
multi-gigabyte `super.img` files never pass through JavaScript:

```javascript
for (const image of info.images) {
    if (!image.partition) continue;
    await dioxamine.fastboot.flashFile(
        image.partition,
        dest + "/" + image.entry,
        function (p) {
            console.log(image.partition, p.percentage + "%");
        }
    );
}
await dioxamine.fastboot.reboot("system");
```

The device must already be connected in Fastboot mode in the app. Unlocking the
bootloader wipes the target device: warn the user and require confirmation
before running a flash loop.

## Safety Rules

- Entry names are normalised, and the canonical destination must stay inside
  the extraction directory, so ZIP-slip entries cannot write elsewhere.
- TAR symlinks and hardlinks are skipped instead of being materialised.
- Corrupt or truncated archives throw instead of silently producing partial
  images; plugins should surface the error and keep the destination directory
  for inspection.
