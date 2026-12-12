package cn.sanchuang.jianqu.device

/** APP-OPS-09: presentation policy only. Package identity, signer, environment,
 * authorization and current business activity must still be verified before submit. */
internal object LauncherUpgradePolicy {
    enum class Decision { SILENT_PATCH, REQUIRED_PROMPT, REJECT_VERSION }

    private data class Version(val major: Long, val minor: Long, val patch: Long) : Comparable<Version> {
        override fun compareTo(other: Version): Int =
            compareValuesBy(this, other, Version::major, Version::minor, Version::patch)
    }

    private val versionPattern = Regex("(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)")

    private fun parse(name: String, test: Boolean): Version? {
        val canonical = if (test) {
            if (!name.endsWith("-test")) return null
            name.removeSuffix("-test")
        } else name
        val match = versionPattern.matchEntire(canonical) ?: return null
        val (major, minor, patch) = match.destructured
        return Version(major.toLongOrNull() ?: return null, minor.toLongOrNull() ?: return null,
            patch.toLongOrNull() ?: return null)
    }

    fun decide(currentName: String, currentCode: Long, targetName: String, targetCode: Long,
               test: Boolean, forcePrompt: Boolean): Decision {
        if (currentCode <= 0 || targetCode <= currentCode || targetCode > 2100000000)
            return Decision.REJECT_VERSION
        val current = parse(currentName, test) ?: return Decision.REJECT_VERSION
        val target = parse(targetName, test) ?: return Decision.REJECT_VERSION
        if (target < current) return Decision.REJECT_VERSION
        // A higher build code with the same release name is not a patch increment.
        if (forcePrompt || target == current || target.major != current.major || target.minor != current.minor)
            return Decision.REQUIRED_PROMPT
        return Decision.SILENT_PATCH
    }
}
