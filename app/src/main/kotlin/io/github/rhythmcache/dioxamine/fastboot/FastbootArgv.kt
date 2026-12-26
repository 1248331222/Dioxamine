package io.github.rhythmcache.dioxamine.fastboot

/**
 * Error raised while parsing or executing a plugin fastboot command.
 * [code] is stable and exposed to JavaScript as `error.code`.
 */
class FastbootExecException(
    val code: String,
    message: String,
    val detail: String? = null,
) : Exception(message)

/** Stable error codes for the plugin fastboot bridge. */
object FastbootExecCodes {
    const val NO_DEVICE = "NO_DEVICE"
    const val UNSUPPORTED_ARG = "UNSUPPORTED_ARG"
    const val CANCELLED = "CANCELLED"
    const val TIMEOUT = "TIMEOUT"
    const val PERMISSION_DENIED = "PERMISSION_DENIED"
    const val FILE_NOT_FOUND = "FILE_NOT_FOUND"
    const val INVALID_ARGUMENT = "INVALID_ARGUMENT"
    const val DEVICE_FAIL = "DEVICE_FAIL"
    const val IO_ERROR = "IO_ERROR"
    const val FASTBOOTD_REQUIRED = "FASTBOOTD_REQUIRED"
    const val ANDROID_INFO_MISMATCH = "ANDROID_INFO_MISMATCH"
    const val ZIP_INVALID = "ZIP_INVALID"
    const val BOOT_IMAGE_INVALID = "BOOT_IMAGE_INVALID"
    const val FORMAT_UNSUPPORTED = "FORMAT_UNSUPPORTED"
}

enum class FastbootStepCommand(val command: String) {
    FLASH("flash"),
    ERASE("erase"),
    REBOOT("reboot"),
    SET_ACTIVE("set_active"),
    GETVAR("getvar"),
    OEM("oem"),
    FLASHING("flashing"),
    GSI("gsi"),
    DELETE_LOGICAL_PARTITION("delete-logical-partition"),
    CREATE_LOGICAL_PARTITION("create-logical-partition"),
    RESIZE_LOGICAL_PARTITION("resize-logical-partition"),
    UPDATE_SUPER("update-super"),
    SNAPSHOT_UPDATE("snapshot-update"),
    FETCH("fetch"),
    STAGE("stage"),
    BOOT("boot"),
    FLASH_RAW("flash:raw"),
    FLASH_ALL("flashall"),
    UPDATE("update"),
    FORMAT("format"),
    DEVICES("devices"),
    HELP("help"),
    CONTINUE("continue"),
    SHUTDOWN("shutdown"),
}

/** A single translated fastboot operation. */
sealed class FastbootStep {
    abstract val command: FastbootStepCommand

    data class Flash(
        val partition: String,
        /** Image path, or null to flash the image already staged on the device. */
        val file: String?,
        val disableVerity: Boolean = false,
        val disableVerification: Boolean = false,
        val force: Boolean = false,
    ) : FastbootStep() {
        override val command = FastbootStepCommand.FLASH
    }

    data class Erase(
        val partition: String,
    ) : FastbootStep() {
        override val command = FastbootStepCommand.ERASE
    }

    data class Reboot(val target: String) : FastbootStep() {
        override val command = FastbootStepCommand.REBOOT
    }

    data class SetActive(val slot: String) : FastbootStep() {
        override val command = FastbootStepCommand.SET_ACTIVE
    }

    data class GetVar(val name: String) : FastbootStep() {
        override val command = FastbootStepCommand.GETVAR
    }

    data class Oem(val args: String) : FastbootStep() {
        override val command = FastbootStepCommand.OEM
    }

    data class Flashing(val arg: String) : FastbootStep() {
        override val command = FastbootStepCommand.FLASHING
    }

    data class Gsi(val args: String) : FastbootStep() {
        override val command = FastbootStepCommand.GSI
    }

    data class DeleteLogicalPartition(val name: String) : FastbootStep() {
        override val command = FastbootStepCommand.DELETE_LOGICAL_PARTITION
    }

    data class CreateLogicalPartition(val name: String, val size: Long) : FastbootStep() {
        override val command = FastbootStepCommand.CREATE_LOGICAL_PARTITION
    }

    data class ResizeLogicalPartition(val name: String, val size: Long) : FastbootStep() {
        override val command = FastbootStepCommand.RESIZE_LOGICAL_PARTITION
    }

    data class UpdateSuper(val name: String, val wipe: Boolean) : FastbootStep() {
        override val command = FastbootStepCommand.UPDATE_SUPER
    }

    data class SnapshotUpdate(val arg: String) : FastbootStep() {
        override val command = FastbootStepCommand.SNAPSHOT_UPDATE
    }

    data class Fetch(val partition: String, val file: String?) : FastbootStep() {
        override val command = FastbootStepCommand.FETCH
    }

    data class Stage(val file: String) : FastbootStep() {
        override val command = FastbootStepCommand.STAGE
    }

    data class Boot(
        /** Kernel/boot image path, or null to boot the image already staged on the device. */
        val file: String?,
        /** Optional ramdisk path (`boot KERNEL RAMDISK`). */
        val ramdisk: String? = null,
        /** Optional second-stage bootloader path (`boot KERNEL RAMDISK SECOND`). */
        val second: String? = null,
        /** Boot image repacking options (`--base`, `--cmdline`, ...). */
        val options: BootImageOptions = BootImageOptions(),
    ) : FastbootStep() {
        override val command = FastbootStepCommand.BOOT
    }

    /** `flash:raw PARTITION KERNEL [RAMDISK [SECOND]]`: build a boot image and flash it. */
    data class FlashRaw(
        val partition: String,
        val kernel: String,
        val ramdisk: String? = null,
        val second: String? = null,
        val options: BootImageOptions = BootImageOptions(),
        val disableVerity: Boolean = false,
        val disableVerification: Boolean = false,
        val force: Boolean = false,
    ) : FastbootStep() {
        override val command = FastbootStepCommand.FLASH_RAW
    }

    /** Shared options for `flashall` / `update <zip>`. */
    data class UpdateOptions(
        val slot: String? = null,
        val wipe: Boolean = false,
        val skipSecondary: Boolean = false,
        val skipReboot: Boolean = false,
        val force: Boolean = false,
        val disableVerity: Boolean = false,
        val disableVerification: Boolean = false,
        val excludeDynamicPartitions: Boolean = false,
        val disableFastbootInfo: Boolean = false,
        val disableSuperOptimization: Boolean = false,
        val fsOptions: Int = 0,
    )

    /** `flashall [DIRECTORY]`: flash a directory of images (`ANDROID_PRODUCT_OUT`). */
    data class FlashAll(
        val directory: String?,
        val options: UpdateOptions,
    ) : FastbootStep() {
        override val command = FastbootStepCommand.FLASH_ALL
    }

    /** `update [ZIP]`: flash an update.zip. */
    data class Update(
        val file: String?,
        val options: UpdateOptions,
    ) : FastbootStep() {
        override val command = FastbootStepCommand.UPDATE
    }

    /** `format[:FS_TYPE[:SIZE]] PARTITION`, or a `-w` wipe task when [wipe] is set. */
    data class Format(
        val partition: String,
        val fsType: String? = null,
        val sizeOverride: String? = null,
        val wipe: Boolean = false,
        val force: Boolean = false,
        val fsOptions: Int = 0,
    ) : FastbootStep() {
        override val command = FastbootStepCommand.FORMAT
    }

    object Help : FastbootStep() {
        override val command = FastbootStepCommand.HELP
    }

    data class Devices(val longListing: Boolean = false) : FastbootStep() {
        override val command = FastbootStepCommand.DEVICES
    }

    object Continue : FastbootStep() {
        override val command = FastbootStepCommand.CONTINUE
    }

    object Shutdown : FastbootStep() {
        override val command = FastbootStepCommand.SHUTDOWN
    }
}

/** Parsed prefix flags shared by `fastboot.exec` and `flashFile` options. */
data class FastbootFlags(
    val slot: String? = null,
    val chunkSize: Long? = null,
    val serial: String? = null,
    val wipe: Boolean = false,
    val disableVerity: Boolean = false,
    val disableVerification: Boolean = false,
    val force: Boolean = false,
    val setActive: Boolean = false,
    val setActiveValue: String? = null,
    val skipReboot: Boolean = false,
    val skipSecondary: Boolean = false,
    val excludeDynamicPartitions: Boolean = false,
    val disableFastbootInfo: Boolean = false,
    val disableSuperOptimization: Boolean = false,
    val fsOptions: Int = 0,
    val longListing: Boolean = false,
    val helpRequested: Boolean = false,
    val bootOptions: BootImageOptions = BootImageOptions(),
    val warnings: List<String> = emptyList(),
)

/** Parsed plan for one `fastboot.exec` invocation. */
data class FastbootPlan(
    val steps: List<FastbootStep>,
    val slot: String? = null,
    val chunkSize: Long? = null,
    val serial: String? = null,
    val warnings: List<String> = emptyList(),
)

/**
 * Tokenizes and translates AOSP-style fastboot command lines into [FastbootPlan]s.
 * Pure Kotlin: no Android or device dependency, safe to unit test.
 */
object FastbootArgvParser {
    val SUPPORTED_COMMANDS: List<String> =
        FastbootStepCommand.entries.map { it.command }

    val SUPPORTED_FLAGS: List<String> =
        listOf(
            "-w",
            "-s <serial>",
            "-S <size>",
            "--slot=a|b|all|other",
            "--set-active[=a|b]",
            "--disable-verity",
            "--disable-verification",
            "--force",
            "--skip-reboot",
            "--skip-secondary",
            "--exclude-dynamic-partitions",
            "--disable-fastboot-info",
            "--disable-super-optimization",
            "--fs-options <opts>",
            "-a",
            "-b <base>",
            "-c <cmdline>",
            "--base <addr>",
            "--cmdline <cmdline>",
            "--kernel-offset <addr>",
            "--ramdisk-offset <addr>",
            "--second-offset <addr>",
            "--tags-offset <addr>",
            "--dtb-offset <addr>",
            "--page-size <size>",
            "--header-version <n>",
            "--os-version <ver>",
            "--os-patch-level <YYYY-MM-DD>",
            "--dtb <file>",
            "--ramdisk <file>",
            "--board <name>",
        )

    private val KNOWN_COMMAND_NAMES: Set<String> =
        SUPPORTED_COMMANDS.toSet() + setOf("format", "reboot-bootloader", "reboot-fastboot")

    private val SLOT_SENSITIVE_FALLBACK =
        setOf(
            "boot",
            "init_boot",
            "vendor_boot",
            "dtbo",
            "vbmeta",
            "vbmeta_system",
            "vbmeta_vendor",
            "recovery",
            "super",
            "system",
            "system_ext",
            "vendor",
            "product",
            "odm",
            "vendor_dlkm",
            "system_dlkm",
            "odm_dlkm",
        )

    private val PC_ONLY_FLAGS =
        setOf("-p", "-i", "-n", "-u", "--unbuffered", "--wipe-and-use-fbe")

    fun tokenize(input: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var hasToken = false
        var i = 0
        while (i < input.length) {
            val c = input[i]
            when {
                quote != null -> {
                    when {
                        c == quote -> {
                            quote = null
                            i++
                        }
                        c == '\\' && quote == '"' && i + 1 < input.length -> {
                            current.append(input[i + 1])
                            i += 2
                        }
                        else -> {
                            current.append(c)
                            i++
                        }
                    }
                }
                c == '\'' || c == '"' -> {
                    quote = c
                    hasToken = true
                    i++
                }
                c == '\\' && i + 1 < input.length -> {
                    current.append(input[i + 1])
                    hasToken = true
                    i += 2
                }
                c.isWhitespace() -> {
                    if (hasToken) {
                        tokens.add(current.toString())
                        current.clear()
                        hasToken = false
                    }
                    i++
                }
                else -> {
                    current.append(c)
                    hasToken = true
                    i++
                }
            }
        }
        if (quote != null) {
            throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Unterminated quote in fastboot command")
        }
        if (hasToken) {
            tokens.add(current.toString())
        }
        return tokens
    }

    fun parse(input: String): FastbootPlan {
        val tokens = tokenize(input)
        // CLI users often paste the full line, including the "fastboot" program name.
        return if (tokens.isNotEmpty() && tokens.first().equals("fastboot", ignoreCase = true)) {
            parse(tokens.drop(1))
        } else {
            parse(tokens)
        }
    }

    /**
     * Parses only leading flags. Returns the flags and the index of the first
     * non-flag token. Used by `flashFile`/`bootFile` options.
     */
    fun parseLeadingFlags(argv: List<String>): Pair<FastbootFlags, Int> {
        var slot: String? = null
        var chunkSize: Long? = null
        var serial: String? = null
        var wipe = false
        var disableVerity = false
        var disableVerification = false
        var force = false
        var setActive = false
        var setActiveValue: String? = null
        var skipReboot = false
        var skipSecondary = false
        var excludeDynamicPartitions = false
        var disableFastbootInfo = false
        var disableSuperOptimization = false
        var fsOptions = 0
        var longListing = false
        var helpRequested = false
        var bootOptions = BootImageOptions()
        val warnings = mutableListOf<String>()
        var i = 0

        fun updateBoot(block: (BootImageOptions) -> BootImageOptions) {
            bootOptions = block(bootOptions)
        }

        while (i < argv.size) {
            val token = argv[i]
            if (token == "--") {
                i++
                break
            }
            if (!token.startsWith("-") || token == "-") break
            i++

            fun valueFor(option: String, inline: String?): String {
                if (inline != null) {
                    if (inline.isEmpty()) {
                        throw FastbootExecException(
                            FastbootExecCodes.INVALID_ARGUMENT,
                            "Option $option requires a non-empty value",
                        )
                    }
                    return inline
                }
                if (i >= argv.size) {
                    throw FastbootExecException(
                        FastbootExecCodes.INVALID_ARGUMENT,
                        "Option $option requires a value",
                    )
                }
                return argv[i++]
            }

            when {
                token.startsWith("--") -> {
                    val eq = token.indexOf('=')
                    val name = if (eq >= 0) token.substring(0, eq) else token
                    val inline = if (eq >= 0) token.substring(eq + 1) else null
                    if (PC_ONLY_FLAGS.contains(name)) {
                        throw FastbootExecException(
                            FastbootExecCodes.UNSUPPORTED_ARG,
                            "Unsupported fastboot option '$name': not applicable on an Android host",
                        )
                    }
                    when (name) {
                        "--verbose" -> {
                            requireNoValue(name, inline)
                        }
                        "--help" -> {
                            requireNoValue(name, inline)
                            helpRequested = true
                        }
                        "--slot" -> {
                            val value = valueFor(name, inline).lowercase()
                            if (value != "all" && value != "other" &&
                                !(value.length == 1 && value[0] in 'a'..'z')
                            ) {
                                throw FastbootExecException(
                                    FastbootExecCodes.INVALID_ARGUMENT,
                                    "Invalid --slot suffix '$value'; expected a single slot letter, all or other",
                                )
                            }
                            if (value == "other") {
                                warnings += "--slot=other will be resolved from getvar current-slot when the device is connected"
                            }
                            slot = value
                        }
                        "--set-active" -> {
                            setActive = true
                            if (inline != null) {
                                if (inline.isEmpty()) {
                                    throw FastbootExecException(
                                        FastbootExecCodes.INVALID_ARGUMENT,
                                        "--set-active requires a slot suffix (a or b) or --slot",
                                    )
                                }
                                setActiveValue = inline.lowercase()
                            }
                        }
                        "--disable-verity" -> {
                            requireNoValue(name, inline)
                            disableVerity = true
                        }
                        "--disable-verification" -> {
                            requireNoValue(name, inline)
                            disableVerification = true
                        }
                        "--force" -> {
                            requireNoValue(name, inline)
                            force = true
                            warnings += "--force skips the pre-flight partition-size and fastbootd checks"
                        }
                        "--skip-reboot" -> {
                            requireNoValue(name, inline)
                            skipReboot = true
                        }
                        "--skip-secondary" -> {
                            requireNoValue(name, inline)
                            skipSecondary = true
                        }
                        "--exclude-dynamic-partitions" -> {
                            requireNoValue(name, inline)
                            excludeDynamicPartitions = true
                        }
                        "--disable-fastboot-info" -> {
                            requireNoValue(name, inline)
                            disableFastbootInfo = true
                        }
                        "--disable-super-optimization" -> {
                            requireNoValue(name, inline)
                            disableSuperOptimization = true
                        }
                        "--fs-options" -> {
                            val raw = valueFor(name, inline)
                            fsOptions = parseFsOptions(raw)
                        }
                        "--base" -> updateBoot { it.copy(base = parseHexValue(name, valueFor(name, inline))) }
                        "--cmdline" -> updateBoot { it.copy(cmdline = valueFor(name, inline)) }
                        "--kernel-offset" ->
                            updateBoot { it.copy(kernelOffset = parseHexValue(name, valueFor(name, inline))) }
                        "--ramdisk-offset" ->
                            updateBoot { it.copy(ramdiskOffset = parseHexValue(name, valueFor(name, inline))) }
                        "--second-offset" ->
                            updateBoot { it.copy(secondOffset = parseHexValue(name, valueFor(name, inline))) }
                        "--tags-offset" ->
                            updateBoot { it.copy(tagsOffset = parseHexValue(name, valueFor(name, inline))) }
                        "--dtb-offset" ->
                            updateBoot { it.copy(dtbOffset = parseHexValue(name, valueFor(name, inline))) }
                        "--page-size" ->
                            updateBoot { it.copy(pageSize = parseIntValue(name, valueFor(name, inline))) }
                        "--header-version" ->
                            updateBoot { it.copy(headerVersion = parseIntValue(name, valueFor(name, inline))) }
                        "--os-version" ->
                            updateBoot { it.copy(osVersion = BootImagePacker.parseOsVersion(valueFor(name, inline))) }
                        "--os-patch-level" ->
                            updateBoot { it.copy(osPatchLevel = BootImagePacker.parseOsPatchLevel(valueFor(name, inline))) }
                        "--dtb" -> updateBoot { it.copy(dtbPath = valueFor(name, inline)) }
                        "--ramdisk" -> updateBoot { it.copy(ramdiskPath = valueFor(name, inline)) }
                        "--board" -> updateBoot { it.copy(board = valueFor(name, inline)) }
                        else ->
                            throw FastbootExecException(
                                FastbootExecCodes.UNSUPPORTED_ARG,
                                "Unsupported fastboot option '$name'",
                            )
                    }
                }
                token.startsWith("-S") -> {
                    val inline = token.substring(2).ifEmpty { null }
                    val raw = valueFor("-S", inline)
                    val parsed = parseSize(raw)
                    if (parsed == 0L) {
                        // AOSP get_sparse_limit(): sparse_limit == 0 means "use the
                        // device's max-download-size", exactly like omitting -S.
                        chunkSize = null
                        warnings += "-S 0 uses the device max-download-size (AOSP semantics)"
                    } else {
                        chunkSize = parsed
                    }
                }
                token.startsWith("-s") -> {
                    val inline = token.substring(2).ifEmpty { null }
                    val value = valueFor("-s", inline)
                    if (value.isBlank()) {
                        throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "-s requires a device serial")
                    }
                    serial = value
                }
                token.startsWith("-b") -> {
                    val inline = token.substring(2).ifEmpty { null }
                    updateBoot { it.copy(base = parseHexValue("-b", valueFor("-b", inline))) }
                }
                token.startsWith("-c") -> {
                    val inline = token.substring(2).ifEmpty { null }
                    updateBoot { it.copy(cmdline = valueFor("-c", inline)) }
                }
                token == "-w" -> wipe = true
                token == "-a" -> setActive = true
                token == "-l" -> longListing = true
                token == "-v" -> {
                    // AOSP verbose mode; accepted, protocol output is already emitted via onOutput.
                }
                token == "-h" -> helpRequested = true
                else -> {
                    if (PC_ONLY_FLAGS.contains(token)) {
                        throw FastbootExecException(
                            FastbootExecCodes.UNSUPPORTED_ARG,
                            "Unsupported fastboot option '$token': not applicable on an Android host",
                        )
                    }
                    throw FastbootExecException(
                        FastbootExecCodes.UNSUPPORTED_ARG,
                        "Unsupported fastboot option '$token'",
                    )
                }
            }
        }

        return FastbootFlags(
            slot = slot,
            chunkSize = chunkSize,
            serial = serial,
            wipe = wipe,
            disableVerity = disableVerity,
            disableVerification = disableVerification,
            force = force,
            setActive = setActive,
            setActiveValue = setActiveValue,
            skipReboot = skipReboot,
            skipSecondary = skipSecondary,
            excludeDynamicPartitions = excludeDynamicPartitions,
            disableFastbootInfo = disableFastbootInfo,
            disableSuperOptimization = disableSuperOptimization,
            fsOptions = fsOptions,
            longListing = longListing,
            helpRequested = helpRequested,
            bootOptions = bootOptions,
            warnings = warnings,
        ) to i
    }

    fun parse(argv: List<String>): FastbootPlan {
        if (argv.isEmpty()) {
            throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "No fastboot command specified")
        }

        val (flags, startIndex) = parseLeadingFlags(argv)
        val steps = mutableListOf<FastbootStep>()
        val warnings = flags.warnings.toMutableList()
        if (flags.helpRequested) {
            return FastbootPlan(steps = listOf(FastbootStep.Help))
        }
        var i = startIndex

        fun nextArg(command: String): String {
            if (i >= argv.size) {
                throw FastbootExecException(
                    FastbootExecCodes.INVALID_ARGUMENT,
                    "Missing argument for '$command'",
                )
            }
            val value = argv[i]
            if (value.startsWith("-") && value != "-") {
                throw FastbootExecException(
                    FastbootExecCodes.UNSUPPORTED_ARG,
                    "Option '$value' must be placed before the command",
                )
            }
            i++
            return value
        }

        fun optionalArg(): String? {
            if (i >= argv.size) return null
            val candidate = argv[i]
            if (candidate.startsWith("-") && candidate != "-") return null
            val lower = candidate.lowercase()
            if (KNOWN_COMMAND_NAMES.contains(lower) || lower.startsWith("format")) return null
            i++
            return candidate
        }

        while (i < argv.size) {
            val rawCommand = argv[i++]
            if (rawCommand.startsWith("-") && rawCommand != "-") {
                throw FastbootExecException(
                    FastbootExecCodes.UNSUPPORTED_ARG,
                    "Option '$rawCommand' must be placed before the command",
                )
            }
            val command = rawCommand.lowercase()
            val baseCommand =
                when {
                    command.startsWith("format") -> "format"
                    command == "flash:raw" -> "flash:raw"
                    else -> command
                }
            when {
                baseCommand == "flash:raw" -> {
                    val partition = nextArg(rawCommand)
                    val kernel = nextArg("flash:raw")
                    val ramdisk = optionalArg()
                    val second = optionalArg()
                    steps += FastbootStep.FlashRaw(
                        partition = partition,
                        kernel = kernel,
                        ramdisk = ramdisk,
                        second = second,
                        options = flags.bootOptions,
                        disableVerity = flags.disableVerity,
                        disableVerification = flags.disableVerification,
                        force = flags.force,
                    )
                }
                baseCommand == "flash" -> {
                    val partition = nextArg("flash")
                    val file = nextArg("flash")
                    steps += FastbootStep.Flash(
                        partition = partition,
                        file = file,
                        disableVerity = flags.disableVerity,
                        disableVerification = flags.disableVerification,
                        force = flags.force,
                    )
                }
                baseCommand == "erase" -> {
                    steps += FastbootStep.Erase(nextArg("erase"))
                }
                baseCommand == "format" -> {
                    val partition = nextArg(rawCommand)
                    val pieces = rawCommand.split(':')
                    val fsType = pieces.getOrNull(1)?.takeIf { it.isNotEmpty() }
                    val sizeOverride = pieces.getOrNull(2)?.takeIf { it.isNotEmpty() }
                    if (pieces.size > 3) {
                        throw FastbootExecException(
                            FastbootExecCodes.INVALID_ARGUMENT,
                            "Invalid format specifier '$rawCommand'; expected format[:FS_TYPE[:SIZE]]",
                        )
                    }
                    steps += FastbootStep.Format(partition, fsType, sizeOverride, fsOptions = flags.fsOptions)
                }
                command == "reboot" -> {
                    var target = "system"
                    if (i < argv.size) {
                        val candidate = argv[i]
                        if (!candidate.startsWith("-") && !KNOWN_COMMAND_NAMES.contains(candidate.lowercase())) {
                            target = candidate
                            i++
                        }
                    }
                    steps += FastbootStep.Reboot(target)
                }
                command == "reboot-bootloader" -> steps += FastbootStep.Reboot("bootloader")
                command == "reboot-fastboot" -> steps += FastbootStep.Reboot("fastboot")
                command.startsWith("reboot-") && command.length > "reboot-".length ->
                    steps += FastbootStep.Reboot(command.removePrefix("reboot-"))
                command == "set_active" -> {
                    steps += FastbootStep.SetActive(nextArg("set_active").lowercase())
                }
                command == "getvar" -> {
                    steps += FastbootStep.GetVar(nextArg("getvar"))
                }
                command == "oem" -> {
                    if (i >= argv.size) {
                        throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Missing arguments for 'oem'")
                    }
                    val args = argv.subList(i, argv.size).joinToString(" ")
                    i = argv.size
                    steps += FastbootStep.Oem(args)
                }
                command == "gsi" -> {
                    if (i >= argv.size) {
                        throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Missing arguments for 'gsi'")
                    }
                    val args = argv.subList(i, argv.size).joinToString(" ")
                    i = argv.size
                    steps += FastbootStep.Gsi(args)
                }
                command == "flashing" -> {
                    val arg = nextArg("flashing").lowercase()
                    if (arg !in setOf("lock", "unlock", "lock_critical", "unlock_critical", "get_unlock_ability")) {
                        throw FastbootExecException(
                            FastbootExecCodes.UNSUPPORTED_ARG,
                            "Unsupported 'flashing' argument '$arg'",
                        )
                    }
                    steps += FastbootStep.Flashing(arg)
                }
                command == "delete-logical-partition" -> {
                    steps += FastbootStep.DeleteLogicalPartition(nextArg("delete-logical-partition"))
                }
                command == "create-logical-partition" -> {
                    val name = nextArg("create-logical-partition")
                    val size = parseSize(nextArg("create-logical-partition"))
                    steps += FastbootStep.CreateLogicalPartition(name, size)
                }
                command == "resize-logical-partition" -> {
                    val name = nextArg("resize-logical-partition")
                    val size = parseSize(nextArg("resize-logical-partition"))
                    steps += FastbootStep.ResizeLogicalPartition(name, size)
                }
                command == "update-super" -> {
                    val spec = nextArg("update-super")
                    val idx = spec.indexOf(':')
                    if (idx < 0) {
                        if (spec.isBlank()) {
                            throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "update-super requires a partition name")
                        }
                        steps += FastbootStep.UpdateSuper(spec, wipe = false)
                    } else {
                        val name = spec.substring(0, idx)
                        val suffix = spec.substring(idx + 1).lowercase()
                        if (suffix != "wipe") {
                            throw FastbootExecException(
                                FastbootExecCodes.INVALID_ARGUMENT,
                                "Invalid update-super option '$suffix'; expected ':wipe'",
                            )
                        }
                        if (name.isEmpty()) {
                            throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "update-super requires a partition name")
                        }
                        steps += FastbootStep.UpdateSuper(name, wipe = true)
                    }
                }
                command == "snapshot-update" -> {
                    val arg = nextArg("snapshot-update").lowercase()
                    if (arg != "cancel" && arg != "merge") {
                        throw FastbootExecException(
                            FastbootExecCodes.INVALID_ARGUMENT,
                            "Invalid snapshot-update argument '$arg'; expected cancel or merge",
                        )
                    }
                    steps += FastbootStep.SnapshotUpdate(arg)
                }
                command == "fetch" -> {
                    val partition = nextArg("fetch")
                    // AOSP's `fetch PARTITION OUT_FILE` requires an output file.
                    val file = nextArg("fetch")
                    steps += FastbootStep.Fetch(partition, file)
                }
                command == "stage" -> steps += FastbootStep.Stage(nextArg("stage"))
                command == "boot" -> {
                    // AOSP: `boot KERNEL [RAMDISK [SECOND]]` requires a kernel argument.
                    val file = nextArg("boot")
                    val ramdisk = optionalArg()
                    val second = if (ramdisk != null) optionalArg() else null
                    steps += FastbootStep.Boot(file, ramdisk, second, flags.bootOptions)
                }
                command == "continue" -> steps += FastbootStep.Continue
                command == "shutdown" -> steps += FastbootStep.Shutdown
                command == "flashall" || command == "update" -> {
                    if (flags.slot == "all") {
                        warnings += "--slot=all is not supported for ${rawCommand}; secondary slot images will not be flashed"
                    }
                    val options =
                        FastbootStep.UpdateOptions(
                            slot = flags.slot,
                            wipe = flags.wipe,
                            skipSecondary = flags.skipSecondary || flags.slot == "all",
                            skipReboot = flags.skipReboot,
                            force = flags.force,
                            disableVerity = flags.disableVerity,
                            disableVerification = flags.disableVerification,
                            excludeDynamicPartitions = flags.excludeDynamicPartitions,
                            disableFastbootInfo = flags.disableFastbootInfo,
                            disableSuperOptimization = flags.disableSuperOptimization,
                            fsOptions = flags.fsOptions,
                        )
                    if (command == "flashall") {
                        steps += FastbootStep.FlashAll(optionalArg(), options)
                    } else {
                        steps += FastbootStep.Update(optionalArg(), options)
                    }
                    if (!flags.skipReboot) {
                        steps += FastbootStep.Reboot("system")
                    }
                }
                command == "devices" -> steps += FastbootStep.Devices(flags.longListing)
                command == "help" -> steps += FastbootStep.Help
                else ->
                    throw FastbootExecException(
                        FastbootExecCodes.UNSUPPORTED_ARG,
                        "Unsupported fastboot command '$rawCommand'",
                    )
            }
        }

        if (flags.wipe) {
            // AOSP -w creates WipeTasks for userdata, cache and metadata.
            steps.add(0, FastbootStep.Format("userdata", wipe = true, force = flags.force, fsOptions = flags.fsOptions))
            steps.add(1, FastbootStep.Format("cache", wipe = true, force = flags.force, fsOptions = flags.fsOptions))
            steps.add(2, FastbootStep.Format("metadata", wipe = true, force = flags.force, fsOptions = flags.fsOptions))
        }

        if (flags.setActive) {
            val suffix =
                flags.setActiveValue
                    ?: when (flags.slot) {
                        "a", "b", "other" -> flags.slot
                        else -> throw FastbootExecException(
                            FastbootExecCodes.INVALID_ARGUMENT,
                            "--set-active requires a slot suffix (a, b or other), for example --set-active=a",
                        )
                    }
            if (suffix == "all" || suffix.isEmpty()) {
                throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Invalid --set-active suffix '$suffix'")
            }
            val setActiveStep = FastbootStep.SetActive(suffix)
            // AOSP Main(): immediate commands run during parsing, SetActive is sent before
            // queued tasks (flash/reboot/-w wipe tasks), and queued tasks run afterwards.
            fun isQueued(step: FastbootStep): Boolean =
                step is FastbootStep.Flash ||
                    step is FastbootStep.Reboot ||
                    (step is FastbootStep.Format && step.wipe)
            val immediate = steps.filterNot(::isQueued)
            val queued = steps.filter(::isQueued)
            steps.clear()
            steps += immediate
            steps += setActiveStep
            steps += queued
        }

        if (steps.isEmpty()) {
            throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "No fastboot command specified")
        }

        // Slot expansion is intentionally deferred to the execution layer: AOSP
        // asks the device (`getvar has-slot:<partition>` and `current-slot`)
        // instead of guessing from a hard-coded partition list.
        return FastbootPlan(
            steps = steps,
            slot = flags.slot,
            chunkSize = flags.chunkSize,
            serial = flags.serial,
            warnings = warnings,
        )
    }

    private fun parseFsOptions(raw: String): Int {
        var options = 0
        for (item in raw.split(",")) {
            when (item) {
                "casefold" -> options = options or (1 shl 0)
                "projid" -> options = options or (1 shl 1)
                "compress" -> options = options or (1 shl 2)
                else -> throw FastbootExecException(
                    FastbootExecCodes.INVALID_ARGUMENT,
                    "Unsupported fs-options value '$item'",
                )
            }
        }
        return options
    }

    fun parseSize(raw: String): Long {
        val text = raw.trim()
        if (text.isEmpty()) {
            throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Empty size value")
        }
        val last = text.last().uppercaseChar()
        val multiplier =
            when (last) {
                'K' -> 1024L
                'M' -> 1024L * 1024L
                'G' -> 1024L * 1024L * 1024L
                else -> 1L
            }
        val number = if (multiplier == 1L) text else text.substring(0, text.length - 1)
        val value =
            number.toLongOrNull()
                ?: throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Invalid size '$raw'")
        if (value < 0) {
            throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Size cannot be negative: '$raw'")
        }
        if (multiplier > 1 && value > Long.MAX_VALUE / multiplier) {
            throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Size is too large: '$raw'")
        }
        return value * multiplier
    }

    /** AOSP `strtoul(..., 16)`: unprefixed values are hexadecimal. */
    private fun parseHexValue(
        option: String,
        raw: String,
    ): Long {
        val text =
            raw.trim().removePrefix("0x").removePrefix("0X")
        val value = text.toLongOrNull(16)
        if (value == null || value < 0) {
            throw FastbootExecException(
                FastbootExecCodes.INVALID_ARGUMENT,
                "Invalid hexadecimal value for $option: '$raw'",
            )
        }
        return value
    }

    /** AOSP `strtoul(..., 0)`: `0x` means hex, otherwise decimal. */
    private fun parseIntValue(
        option: String,
        raw: String,
    ): Int {
        val text = raw.trim()
        val value =
            if (text.startsWith("0x", ignoreCase = true)) {
                text.substring(2).toIntOrNull(16)
            } else {
                text.toIntOrNull()
            }
        if (value == null || value < 0) {
            throw FastbootExecException(
                FastbootExecCodes.INVALID_ARGUMENT,
                "Invalid value for $option: '$raw'",
            )
        }
        return value
    }

    fun isKnownCommand(token: String): Boolean = KNOWN_COMMAND_NAMES.contains(token.lowercase())

    fun applySlot(partition: String, slot: String?): List<String> {
        if (slot == null) return listOf(partition)
        if (slot == "other") {
            throw FastbootExecException(FastbootExecCodes.UNSUPPORTED_ARG, "--slot=other is not supported")
        }
        if (!fallbackHasSlot(partition)) return listOf(partition)
        val (base, _) = stripSlotSuffix(partition)
        return if (slot == "all") listOf("${base}_a", "${base}_b") else listOf("${base}_$slot")
    }

    fun fallbackHasSlot(partition: String): Boolean {
        val base = stripSlotSuffix(partition).first
        return SLOT_SENSITIVE_FALLBACK.contains(base)
    }

    fun stripSlotSuffix(partition: String): Pair<String, String?> =
        when {
            partition.endsWith("_a") -> partition.dropLast(2) to "a"
            partition.endsWith("_b") -> partition.dropLast(2) to "b"
            else -> partition to null
        }

    private fun requireNoValue(option: String, inline: String?) {
        if (inline != null) {
            throw FastbootExecException(
                FastbootExecCodes.INVALID_ARGUMENT,
                "Option $option does not take a value",
            )
        }
    }
}
