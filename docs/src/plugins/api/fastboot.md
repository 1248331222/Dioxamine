# Fastboot Protocol API

The Fastboot API provides direct communication with Android devices in bootloader / Fastboot mode over USB.

Plugins can inspect device variables, run raw wire-format commands, flash partitions from SAF-picked images with real-time progress callbacks, live boot images directly into RAM, switch active slots, and reboot.

## Permission Requirement

All methods under `dioxamine.fastboot.*` require the `"fastboot"` permission declared in `plugin.json`:

```json
{
  "permissions": {
    "fastboot": [
      "fastboot"
    ],
    "common": [
      "saf"
    ]
  }
}
```

When invoked, Dioxamine prompts the user once to authorize Fastboot USB access. Once authorized, the plugin has direct, unrestricted bootloader access.

---

## 1. Device Presence

### `dioxamine.fastboot.getActiveDevice()`

Checks whether a device is connected in Fastboot mode over USB.

#### Signature
```typescript
dioxamine.fastboot.getActiveDevice(): Promise<FastbootDeviceStatus | null>
```

#### Return Type
```typescript
interface FastbootDeviceStatus {
    connected: boolean;
    id?: string;         // e.g. "fastboot:XXXXXXXX"
    label?: string;      // Device product name or serial
    deviceName?: string; // USB sysfs path (e.g. "/dev/bus/usb/001/002")
}
```

#### Example
```javascript
const device = await dioxamine.fastboot.getActiveDevice();
if (!device || !device.connected) {
    console.error("No Fastboot device connected. Connect device via USB OTG in bootloader mode.");
    return;
}
console.log(`Connected to ${device.label} (${device.id})`);
```

---

## 2. Bootloader Variables

### `dioxamine.fastboot.getVariable(name)` (alias: `getVar`)

Queries a single bootloader variable (sends `getvar:<name>`).

#### Signature
```typescript
dioxamine.fastboot.getVariable(name: string): Promise<string>
```

#### Example
```javascript
const product = await dioxamine.fastboot.getVariable("product");
const currentSlot = await dioxamine.fastboot.getVariable("current-slot");
const unlocked = await dioxamine.fastboot.getVariable("unlocked");

console.log(`Device: ${product}, Current Slot: ${currentSlot}, Unlocked: ${unlocked}`);
```

### `dioxamine.fastboot.getAllVariables()` (alias: `getAllVars`)

Queries all variables reported by the bootloader (sends `getvar:all`).

#### Signature
```typescript
dioxamine.fastboot.getAllVariables(): Promise<Record<string, string>>
```

#### Example
```javascript
const vars = await dioxamine.fastboot.getAllVariables();
for (const [key, value] of Object.entries(vars)) {
    console.log(`${key}: ${value}`);
}
```

---

## 3. Raw Protocol Commands

### `dioxamine.fastboot.rawCommand(command)`

Executes any raw wire-protocol Fastboot command. Useful for OEM-specific commands (`oem ...`), partition management, or any wire command not wrapped by helper methods.

#### Signature
```typescript
dioxamine.fastboot.rawCommand(command: string): Promise<{
    response: string;
    info: string[];
}>
```

- `response`: Final response string sent by the device (e.g. status or output).
- `info`: Array of intermediate `INFO` lines returned by the device during execution.

#### Example
```javascript
// Run OEM device info command
const result = await dioxamine.fastboot.rawCommand("oem device-info");
console.log("Device info response:", result.response);
result.info.forEach(line => console.log("INFO:", line));
```

---

## 4. Partition Operations

### `dioxamine.fastboot.erase(partition)`

Erases a partition on the device (sends `erase:<partition>`).

#### Signature
```typescript
dioxamine.fastboot.erase(partition: string): Promise<{
    response: string;
    info: string[];
}>
```

#### Example
```javascript
await dioxamine.fastboot.erase("cache");
console.log("Cache partition erased");
```

### `dioxamine.fastboot.setActiveSlot(slot)`

Switches the active boot slot on A/B devices (sends `set_active:<slot>`).

#### Signature
```typescript
dioxamine.fastboot.setActiveSlot(slot: string): Promise<{
    response: string;
    info: string[];
}>
```

#### Example
```javascript
await dioxamine.fastboot.setActiveSlot("b");
console.log("Switched active slot to B");
```

---

## 5. Flashing & Booting Images (SAF Integration)

Both `flash` and `boot` accept a `safRequestId` obtained from `dioxamine.requestFilePicker("open")`. The file stream is passed directly to the device over USB bulk endpoints with zero intermediate buffering.

### `dioxamine.fastboot.flash(partition, safRequestId, onProgress?)`

Flashes an image picked by the user into the specified partition.

#### Signature
```typescript
dioxamine.fastboot.flash(
    partition: string,
    safRequestId: string,
    onProgress?: (progress: { current: number; total: number; percentage: number }) => void
): Promise<{
    success: boolean;
    bytesTransferred: number;
}>
```

#### Example
```javascript
// 1. Prompt user to select image
const file = await dioxamine.requestFilePicker("open");

// 2. Flash with progress tracking
await dioxamine.fastboot.flash("boot", file.requestId, (p) => {
    console.log(`Flashing boot: ${p.percentage}% (${p.current} / ${p.total} bytes)`);
});

console.log("Flashing complete!");
```

### `dioxamine.fastboot.boot(safRequestId, onProgress?)`

Downloads an image picked by the user into device RAM and boots it immediately without writing to flash memory.

#### Signature
```typescript
dioxamine.fastboot.boot(
    safRequestId: string,
    onProgress?: (progress: { current: number; total: number; percentage: number }) => void
): Promise<{
    success: boolean;
    bytesTransferred: number;
}>
```

#### Example
```javascript
const file = await dioxamine.requestFilePicker("open");

await dioxamine.fastboot.boot(file.requestId, (p) => {
    console.log(`Uploading kernel image: ${p.percentage}%`);
});

console.log("Device is booting image...");
```

### `dioxamine.fastboot.stage(safRequestId, onProgress?)`

Stages an image picked by the user into the bootloader memory buffer (via Fastboot `stage` command) without immediately flashing or booting it. This is commonly required for OEM unlock token staging or staging auxiliary payloads.

#### Signature
```typescript
dioxamine.fastboot.stage(
    safRequestId: string,
    onProgress?: (progress: { current: number; total: number; percentage: number }) => void
): Promise<{
    success: boolean;
    bytesTransferred: number;
    response: string;
    info: string[];
}>
```

#### Example
```javascript
const file = await dioxamine.requestFilePicker("open");

const res = await dioxamine.fastboot.stage(file.requestId, (p) => {
    console.log(`Staging payload: ${p.percentage}%`);
});

console.log(`Staged ${res.bytesTransferred} bytes: ${res.response}`);
```

### `dioxamine.fastboot.stageData(dataBase64, onProgress?)`

Stages in-memory raw binary data (encoded as a base64 string) directly into the bootloader memory buffer. Useful for staging dynamically received payloads, OEM unlock signatures, or tokens directly from network APIs without creating a temporary SAF file.

#### Signature
```typescript
dioxamine.fastboot.stageData(
    dataBase64: string,
    onProgress?: (progress: { current: number; total: number; percentage: number }) => void
): Promise<{
    success: boolean;
    bytesTransferred: number;
    response: string;
    info: string[];
}>
```

#### Example
```javascript
// Stage raw token signature received from unlock server
const stageResult = await dioxamine.fastboot.stageData(tokenBase64);
if (stageResult.success) {
    await dioxamine.fastboot.rawCommand("oem unlock");
}
```

---

## 6. Power & Lifecycle Controls

### `dioxamine.fastboot.reboot(target?)`

Reboots the device.

#### Signature
```typescript
dioxamine.fastboot.reboot(target?: "system" | "bootloader" | "recovery" | "fastboot" | string): Promise<{ success: boolean }>
```

- Default: `"system"` (normal device boot).
- Targets: `"bootloader"`, `"recovery"`, `"fastboot"`, or custom hardware targets (e.g. `"edl"`).

#### Example
```javascript
// Reboot to recovery
await dioxamine.fastboot.reboot("recovery");

// Normal reboot to system
await dioxamine.fastboot.reboot();
```

### `dioxamine.fastboot.continueBoot()`

Resumes normal boot sequence without resetting (sends `continue`).

```javascript
await dioxamine.fastboot.continueBoot();
```

### `dioxamine.fastboot.shutdown()`

Powers down the connected device (sends `shutdown`).

```javascript
await dioxamine.fastboot.shutdown();
```

### `dioxamine.fastboot.setLockMode(mode)`

Changes bootloader lock state (sends `flashing <mode>`).

#### Signature
```typescript
dioxamine.fastboot.setLockMode(mode: "lock" | "unlock" | "lock_critical" | "unlock_critical"): Promise<{
    response: string;
    info: string[];
}>
```

```javascript
await dioxamine.fastboot.setLockMode("unlock");
```

---

## 7. Parameterized CLI Execution (`fastboot.exec`)

Added in the enhanced build (applicationId `io.github.rhythmcache.dioxamine.enhanced`,
version 0.0.10 / versionCode 10010). Plugins can pass AOSP-style flags and commands
instead of fixed-arity bridge methods. Always feature-detect:

```javascript
if (typeof dioxamine.fastboot.exec !== 'function') {
    throw new Error("This build does not support fastboot.exec");
}
```

### Signature

```typescript
dioxamine.fastboot.exec(
    argv: string[] | string,
    options?: {
        dryRun?: boolean,
        chunkSize?: number,
        onOutput?: (text: string) => void,
        onProgress?: (p: { current: number, total: number, percentage: number, status: string }) => void
    }
): Promise<{
    exitCode: number,
    stdout: string,
    stderr: string,
    steps: string[],
    warnings: string[]
}>
```

- `argv` may be an array or a single command line (quotes and backslash escapes
  are parsed, an optional leading `fastboot` token is ignored).
- A device-reported `FAIL` sets `exitCode = 1` and puts the device message in
  `stderr`; the promise still resolves so scripts can inspect the result.
- Parser/permission/device/IO errors reject with an `Error` carrying a stable
  `code` (see below) and a clean `message`.
- `dryRun: true` returns the translated step list without touching the device.
- `onOutput` streams `INFO`/step lines while the command runs.
- All steps of one `exec` run serially under a host-side mutex.

### Supported flags and commands

Flags (must appear before the command, like AOSP fastboot):

| Flag | Meaning |
| :--- | :--- |
| `-w` | AOSP `WipeTask`: query `partition-type`, `erase`, then attempt `format` for `userdata`, `cache`, `metadata` (skip formatting when type/generator is unavailable); cancel a pending snapshot first when `--force` is set |
| `-s <serial>` | Select the fastboot device (see `listDevices`/`selectDevice`) |
| `-S <size>` | Chunk limit, e.g. `-S 64M`, `-S 4M`; `0` behaves like unset and uses the device `max-download-size` (AOSP `get_sparse_limit()` semantics) |
| `--slot=<letter>|all|other` | Resolved at execution time via `has-slot:<partition>`, `current-slot` and `slot-count`; single-letter slots are validated against `slot-count` (supports more than 2 slots), `all` expands by `slot-count`, `other` picks the next slot; `has-slot` failure is treated as unslotted unless `--slot=all`, which errors like AOSP |
| `--set-active=<letter>|other` / `-a` | AOSP order: immediate commands run first, then `SetActive`, then queued tasks (`flash`, `reboot`, `-w` wipe); `other` is resolved on the device |
| `--disable-verity` | Rewrite vbmeta flags bit0 before flashing |
| `--disable-verification` | Rewrite vbmeta flags bit1 before flashing |
| `--force` | Skip `android-info.txt` requirements (AOSP `CheckRequirements`) and the fastbootd gate for dynamic partitions in `flashall`/`update`; does not change plain `flash` semantics |
| `--skip-reboot` | Do not append the implicit `reboot system` after `flashall` / `update` |
| `--skip-secondary` | Do not flash `*_other.img` images to the secondary slot |
| `--exclude-dynamic-partitions` | Skip images whose partition is logical (from `super_empty.img`) |
| `--disable-fastboot-info` | Force the AOSP images table; by default `flashall`/`update` parse `fastboot-info.txt` when present |
| `--disable-super-optimization` | Accepted; the simple flash path is currently always used |
| `--fs-options <opts>` | Parses `casefold`, `projid`, `compress` and passes them to `mke2fs` / `make_f2fs` (AOSP `ParseFsOption`); reports `FORMAT_UNSUPPORTED` when no generator is available |
| `-b <addr>`, `--base <addr>` | Boot image base address (hex) |
| `-c <cmdline>`, `--cmdline <cmdline>` | Boot image command line |
| `--kernel-offset`, `--ramdisk-offset`, `--second-offset`, `--tags-offset`, `--dtb-offset` | Boot image load offsets (hex) |
| `--page-size <size>` | Boot image page size for header v0-v2 (default 2048) |
| `--header-version <n>` | Boot image header version 0-4 |
| `--os-version <ver>` | `MAJOR[.MINOR[.PATCH]]` |
| `--os-patch-level <YYYY-MM-DD>` | Security patch level |
| `--dtb <file>` | DTB image, header version 2 only |
| `--ramdisk <file>` | Ramdisk image for repacking |
| `--board <name>` | Boot image board name (legacy header) |

Commands: `flash <partition> <file>` (the filename is required, matching AOSP), `erase <partition>`,
`format[:fs[:size]] <partition>`, `reboot [system|bootloader|recovery|fastboot]`,
`reboot-bootloader`, `reboot-fastboot`, any `reboot-<target>` (e.g. `reboot-edl`), `set_active <slot>`, `getvar <name|all>`,
`oem <args>`, `flashing <lock|unlock|lock_critical|unlock_critical|get_unlock_ability>`,
`gsi <args>`, `delete-logical-partition <name>`,
`create-logical-partition <name> <size>`,
`resize-logical-partition <name> <size>`, `update-super <name>[:wipe]`,
`snapshot-update <cancel|merge>`, `fetch <partition> <destPath>`,
`stage <file>`, `boot <kernel> [ramdisk [second]]` (kernel is required, matching AOSP), `flash:raw <partition> <kernel> [ramdisk [second]]`,
`flashall [directory]` (defaults to `ANDROID_PRODUCT_OUT`), `update [zip]` (defaults to `update.zip` in the current directory), `continue`, `shutdown`.

Explicitly unsupported (reject with `UNSUPPORTED_ARG`, never silently ignored):
host-only flags (`-p`, `-i`, `-n`, `-u`, `--unbuffered`,
`--wipe-and-use-fbe`), host-side `connect`/`disconnect`, and any unknown option or command. (`devices`/`-l`, `-h`/`help`, `-v` are accepted.)
The error message names the unsupported token.

### Flash preflight (AOSP aligned)

Plain `fastboot flash` does not run host-side partition-existence, size, or
fastbootd preflight checks; it sends `download:` and `flash:<partition>` and lets
the bootloader return `OKAY`/`FAIL`. OEM aliases such as `partition_ab` are passed
through unchanged (AOSP `do_for_partition()` only appends a slot suffix when
`has-slot:<given name>` is `yes`).

`FastbootClient.flash` still performs the two AOSP `do_flash()` pre-download steps:

- When `getvar is-logical:<partition>` is `yes`, send `resize-logical-partition`
  to the expanded image size first.
- For a raw non-logical image ending in an `AVBf` footer whose `partition-size`
  is larger, relocate the footer to the partition end and increase the download
  size.

`--force` skips `android-info.txt` requirements and the fastbootd gate for dynamic
partitions in `flashall`/`update`; it does not change plain `flash` semantics.

### Verity/vbmeta rewriting

`--disable-verity` and `--disable-verification` are never sent to the device.
Before flashing the host reads the image:

1. `AVB0` magic at offset 0 means a standalone vbmeta image.
2. `ANDR` (`ANDROID!`) means a boot-type image; if the last 64 bytes are an
   `AVBf` footer, the footer's `vbmeta_offset` locates an embedded vbmeta header.
3. The flags field (32-bit big-endian at structure offset 120, low byte at
   offset 123; bit0 = disable-verity, bit1 = disable-verification) is ORed
   during transfer; the source file and unrelated flag bits are left unchanged.
4. No full temporary image copy is created for the patch.

Only partition names ending in `vbmeta`, `vbmeta_a`, or `vbmeta_b` are rewritten,
matching AOSP's `EndsWith` rule; `vbmeta_system` is not matched. Requested flag
bits are ORed into the low byte while all other existing flags are preserved.
Non-vbmeta images are flashed unchanged with a warning in `stderr`/`warnings`.

### Boot image repacking (`boot`, `flash:raw`, `bootFile`)

`boot KERNEL [RAMDISK [SECOND]]` and `flash:raw PARTITION KERNEL [RAMDISK [SECOND]]`
follow AOSP `LoadBootableImage()`:

- If `KERNEL` starts with `ANDROID!` it is already a boot image: it is used
  as-is, and `--cmdline` / `-c` patches the header in place (v0-v2 offset 64,
  v3+ offset 44). Passing a ramdisk together with a boot image is rejected
  (`BOOT_IMAGE_INVALID`).
- Otherwise a boot image is built with `mkbootimg` semantics for header
  versions 0-4, using the AOSP fastboot defaults: base `0x10000000`, kernel
  offset `0x8000`, ramdisk offset `0x01000000`, second offset `0x00f00000`,
  tags offset `0x100`, dtb offset `0x01100000`, page size 2048.
- Header v0-v2 use page alignment and zero `id[]` (like AOSP fastboot's
  `bootimg_utils.cpp`); v3/v4 use a fixed 4096-byte page and reject second/dtb.
- `--dtb` requires header version 2.
- The generated image is written to a temporary cache file, flashed/booted, then
  deleted. `--disable-verity` / `--disable-verification` are ignored by
  `flash:raw` (AOSP flashes the image unchanged).

### Update packages (`flashall`, `update <zip>`)

- `update <zip>` opens the zip; `flashall <directory>` reads a local directory
  (Android has no `ANDROID_PRODUCT_OUT`, so the directory must be given).
- `android-info.txt` is required and checked with AOSP `CheckRequirements()`
  rules (`require`/`reject`, `require-for-product`, `product`/`board` alias,
  `|` alternatives, trailing `*` prefix match, `partition-exists`). A mismatch
  rejects with `ANDROID_INFO_MISMATCH` unless `--force` is passed.
- Images follow the AOSP `images` table: boot-critical partitions first, then
  `update-super` when `super_empty.img` is present, then normal OS partitions.
  `*_other.img` images flash to the secondary slot unless `--skip-secondary`.
  `bootloader.img`, `cache.img`, `radio.img`, `super.img`, `userdata.img`
  (`ImageType::Extra`) are not flashed by `flashall`/`update`.
- Dynamic partitions are detected from `super_empty.img` metadata (liblp). If
  the device is not in fastbootd, the host reboots into fastbootd and waits for
  reconnect before flashing them (unless `--force`). Each dynamic partition is
  resized to 0 before its first flash (AOSP `AddResizeTasks`).
- The active slot is set before flashing when the device supports A/B. A
  non-`none` `snapshot-update-status` cancels the pending snapshot first.
- `--skip-reboot` suppresses the implicit `reboot system` appended after
  `flashall`/`update`.
- `--disable-fastboot-info` and `--disable-super-optimization` are accepted;
  `fastboot-info.txt` parsing and the optimized super path are not implemented,
  the simple path is used.

### `format[:fs[:size]] <partition>`

Follows AOSP `fb_perform_format()`:

- Queries `partition-type:<partition>` and `partition-size:<partition>`, with
  optional `fs` and `size` overrides (warns when they differ from the device).
- Supports `ext4` and `f2fs` only; other types reject with `FORMAT_UNSUPPORTED`.
- Generates the filesystem image with `mke2fs` / `make_f2fs` from `PATH`
  (AOSP's `fs.cpp` arguments, including `erase-block-size` / `logical-block-size`
  stride calculation), then flashes it. The binaries are not bundled with the
  app; when they are missing, `format` rejects with `FORMAT_UNSUPPORTED` rather
  than silently degrading to erase.

### Example

```javascript
const result = await dioxamine.fastboot.exec(
    "fastboot --disable-verity --disable-verification -S 64M flash vbmeta /sdcard/Download/vbmeta.img",
    {
        onOutput: text => console.log(text),
        onProgress: p => console.log(`${p.percentage}% ${p.status}`)
    }
);
if (result.exitCode !== 0) console.error(result.stderr);
```

For multi-command scripts call `exec` once per command, or combine several
commands in one `argv` array; steps always run in order.

---

## 8. Parameterized `flashFile` / `bootFile`

### `dioxamine.fastboot.flashFile(partition, path, onProgress, options?)`

The old 3-argument call is unchanged. A 4th `options` object enables:

```typescript
{
    maxChunkSize?: number | string,   // bytes or "64M"/"4M"/"512K"
    prefixParams?: string | string[], // e.g. "--disable-verity --disable-verification" or ["--slot=a"]
    disableVerity?: boolean,
    disableVerification?: boolean,
    slot?: "a" | "b" | "all" | "other",
    force?: boolean
}
```

`maxChunkSize` is passed to `FastbootClient.flash(..., maxChunkSize)`.
`prefixParams`/verity flags use the same rewriting as `exec`. Unknown option
keys or unsupported flags reject with `UNSUPPORTED_ARG`.

```javascript
await dioxamine.fastboot.flashFile("vbmeta", "/sdcard/Download/vbmeta.img",
    p => console.log(p.percentage + "%"),
    { prefixParams: ["--disable-verity", "--disable-verification"], maxChunkSize: "64M" }
);
```

### `dioxamine.fastboot.bootFile(path, onProgress, options?)`

```typescript
options?: { base?: string, cmdline?: string, dtb?: string, ramdisk?: string, serial?: string }
```

`base`, `cmdline`, `dtb` and `ramdisk` use the same boot image repacking as
`boot`/`flash:raw` (see above). `serial` selects the fastboot device. Plain
`bootFile(path, onProgress)` works as before. `getHostCapabilities()` reports
`fastboot.bootOptions: true`.

---

## 9. Cancel, Stage, Fetch, Capabilities

- `fastboot.cancel()` — request cancellation of the operation in flight. Cancellation
  is checked between chunks/commands; a single USB chunk already being written
  cannot be rolled back, so reconnect may be required. The running call rejects
  with code `CANCELLED`.
- `fastboot.stageFile(path, onProgress)` — stage from a host path.
- `fastboot.fetch(partition, destPath?, onProgress)` — fetch a partition into a
  host file (omitted path → app cache temp file, path returned); large data never
  passes through JavaScript. The host follows AOSP: it reads `max-fetch-size`
  and `partition-size`, then loops `fetch:<partition>:<offset>:<size>` chunks.
  A device without `max-fetch-size` reports fetch as unsupported.
- `dioxamine.getHostCapabilities()` — async JSON describing what the host really
  supports:

```json
{
  "appVersionCode": 10041,
  "appVersionName": "0.0.41",
  "applicationId": "io.github.rhythmcache.dioxamine.enhanced",
  "fastboot": {
    "exec": true, "flashOptions": true, "bootOptions": true,
    "flashRaw": true, "updatePackages": true, "format": true,
    "listDevices": true, "selectDevice": true, "connectTcp": true,
    "disconnect": true, "waitForDevice": true, "cancel": true,
    "stageFile": true, "fetch": true, "verityRewrite": true,
    "supportedCommands": ["..."], "supportedFlags": ["..."]
  },
  "adb": { "listDevices": true, "selectDevice": true, "connectTcp": true,
           "disconnect": true, "waitForDevice": true }
}
```

`listDevices`/`selectDevice`/connection fields are `false` when the plugin runner
was opened without the Fastboot view model.

### Device connection management

```javascript
await dioxamine.fastboot.listDevices();
// { supported: true, activeDeviceId, devices: [{id, serial, label, deviceName,
//   transport, mode, state, connected, maxDownloadSize}] }

await dioxamine.fastboot.selectDevice(id);
await dioxamine.fastboot.connectTcp(host, port);
await dioxamine.fastboot.disconnect(id);      // omit id → active/current
await dioxamine.fastboot.waitForDevice(30000, target); // resolves device, rejects TIMEOUT

await dioxamine.adb.listDevices();
await dioxamine.adb.selectDevice(id);
await dioxamine.adb.connectTcp(host, port);
await dioxamine.adb.disconnect(id);
await dioxamine.adb.waitForDevice(30000, target);
```

Fastboot supports one active session at a time: switching/selecting a device
closes the previous connection. ADB supports multiple devices and switches the
active client. Connection management is available when the plugin runner is
wired to the corresponding view model (`supported: false` otherwise).

### Error codes

Errors are JS `Error` objects with `code` and a clean `message`:

`NO_DEVICE`, `UNSUPPORTED_ARG`, `CANCELLED`, `TIMEOUT`, `PERMISSION_DENIED`,
`FILE_NOT_FOUND`, `INVALID_ARGUMENT`, `DEVICE_FAIL`, `IO_ERROR`,
`FASTBOOTD_REQUIRED`,
`ANDROID_INFO_MISMATCH`, `ZIP_INVALID`, `BOOT_IMAGE_INVALID`,
`FORMAT_UNSUPPORTED`.

---

## 10. Compatibility Notes

- `applicationId` changed to `io.github.rhythmcache.dioxamine.enhanced`,
  `versionName` 0.0.10, `versionCode` 10010. The app cannot be installed over the
  official Dioxamine; install side by side. Existing plugin data is not migrated.
- `plugin.json` needs no new permission keys; fastboot still uses
  `"permissions": { "fastboot": ["fastboot"] }`, host paths outside the app
  sandbox also need `"common": ["storage"]`.
- Old methods (`flash`, `flashFile`, `boot`, `bootFile`, `stage`, `stageData`,
  `rawCommand`, `erase`, `reboot`, `getActiveDevice`, `get*Variable`, `fs.*`,
  `archive.*`, `http.download`) keep their previous signatures and behaviour.
