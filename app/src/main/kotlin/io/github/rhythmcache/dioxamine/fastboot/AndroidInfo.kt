package io.github.rhythmcache.dioxamine.fastboot

/**
 * One requirement line from an update.zip `android-info.txt`, parsed with the
 * same rules as AOSP fastboot's `ParseRequirementLine`:
 *
 * - `require product=alpha|beta|gamma`
 * - `require version-bootloader=1234`
 * - `require-for-product:gamma version-bootloader=istanbul|constantinople`
 * - `require partition-exists=vendor`
 * - `reject product=gamma`
 *
 * A trailing `*` in an option is a prefix wildcard. `board` is treated as an
 * alias for `product` (AOSP workaround).
 */
data class AndroidInfoRequirement(
    val name: String,
    val product: String?,
    val invert: Boolean,
    val options: List<String>,
    val partitionExists: Boolean,
)

object AndroidInfo {
    private val REQUIRE = Regex("""^(require\s+|reject\s+)?\s*(\S+)\s*=\s*(.*)$""")
    private val REQUIRE_FOR_PRODUCT = Regex("""^require-for-product:\s*(\S+)\s+(\S+)\s*=\s*(.*)$""")

    fun parse(
        text: String,
        onWarning: (String) -> Unit = {},
    ): List<AndroidInfoRequirement> {
        val result = mutableListOf<AndroidInfoRequirement>()
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parsed = parseLine(line)
            if (parsed == null) {
                onWarning("android-info.txt syntax error: $line")
            } else {
                result += parsed
            }
        }
        return result
    }

    private fun parseLine(line: String): AndroidInfoRequirement? {
        var product: String? = null
        var invert = false
        var name: String
        var rawOptions: String
        val forProduct = REQUIRE_FOR_PRODUCT.matchEntire(line)
        if (forProduct != null) {
            product = forProduct.groupValues[1].trim()
            name = forProduct.groupValues[2].trim()
            rawOptions = forProduct.groupValues[3]
        } else {
            val match = REQUIRE.matchEntire(line) ?: return null
            invert = match.groupValues[1].trim() == "reject"
            name = match.groupValues[2].trim()
            rawOptions = match.groupValues[3]
        }
        if (name == "board") name = "product"
        val options = rawOptions.split("|").map { it.trim() }.filter { it.isNotEmpty() }
        if (options.isEmpty()) return null
        return AndroidInfoRequirement(
            name = name,
            product = product,
            invert = invert,
            options = options,
            partitionExists = name == "partition-exists",
        )
    }
}

object AndroidInfoChecker {
    /**
     * Evaluates [requirements] against device variables. A null [getVar]
     * result means the variable could not be read (AOSP getvar FAIL).
     *
     * Without [force] the first unmet requirement throws
     * [FastbootExecCodes.ANDROID_INFO_MISMATCH]; with [force] it is reported
     * through [onInfo] and flashing continues, matching AOSP `--force`.
     */
    suspend fun check(
        requirements: List<AndroidInfoRequirement>,
        getVar: suspend (String) -> String?,
        force: Boolean,
        onInfo: (String) -> Unit,
    ) {
        val currentProduct = getVar("product").orEmpty()
        for (requirement in requirements) {
            if (requirement.partitionExists) {
                val partition = requirement.options.first()
                val hasSlot = getVar("has-slot:$partition")
                if (hasSlot != "yes" && hasSlot != "no") {
                    // AOSP HandlePartitionExists() dies even with --force.
                    throw FastbootExecException(
                        FastbootExecCodes.ANDROID_INFO_MISMATCH,
                        "Device doesn't have required partition '$partition'",
                    )
                }
                continue
            }
            if (!requirement.product.isNullOrEmpty() && requirement.product != currentProduct) {
                continue
            }
            val value = getVar(requirement.name)
            if (value == null) {
                failOrWarn(
                    force,
                    onInfo,
                    "Could not getvar for '${requirement.name}'",
                )
                continue
            }
            var matched =
                requirement.options.any { option ->
                    option == value ||
                        (option.endsWith("*") && value.startsWith(option.dropLast(1)))
                }
            if (requirement.invert) matched = !matched
            if (!matched) {
                val verb = if (requirement.invert) "rejects" else "requires"
                failOrWarn(
                    force,
                    onInfo,
                    "Device ${requirement.name} is '$value'. Update $verb '${requirement.options.joinToString("' or '")}'",
                )
            }
        }
    }

    private fun failOrWarn(
        force: Boolean,
        onInfo: (String) -> Unit,
        message: String,
    ) {
        if (force) {
            onInfo("WARNING: requirements not met: $message; proceeding due to --force")
        } else {
            throw FastbootExecException(FastbootExecCodes.ANDROID_INFO_MISMATCH, "Requirements not met: $message")
        }
    }
}
