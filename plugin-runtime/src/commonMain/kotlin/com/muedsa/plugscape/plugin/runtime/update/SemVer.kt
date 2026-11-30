package com.muedsa.plugscape.plugin.runtime.update

/**
 * SemVer 2.0：解析、比较。解析失败返回 null，由调用方决定降级为手动更新。
 */
data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: List<String> = emptyList(),
) : Comparable<SemVer> {

    override fun compareTo(other: SemVer): Int {
        compareValues(major, other.major).takeIf { it != 0 }?.let { return it }
        compareValues(minor, other.minor).takeIf { it != 0 }?.let { return it }
        compareValues(patch, other.patch).takeIf { it != 0 }?.let { return it }

        if (preRelease.isEmpty() && other.preRelease.isEmpty()) return 0
        if (preRelease.isEmpty()) return 1
        if (other.preRelease.isEmpty()) return -1

        val limit = minOf(preRelease.size, other.preRelease.size)
        for (index in 0 until limit) {
            val left = preRelease[index]
            val right = other.preRelease[index]
            val leftNumeric = left.toIntOrNull()
            val rightNumeric = right.toIntOrNull()
            val diff = when {
                leftNumeric != null && rightNumeric != null -> leftNumeric.compareTo(rightNumeric)
                leftNumeric != null -> -1
                rightNumeric != null -> 1
                else -> left.compareTo(right)
            }
            if (diff != 0) return diff
        }
        return preRelease.size.compareTo(other.preRelease.size)
    }

    override fun toString(): String = buildString {
        append("$major.$minor.$patch")
        if (preRelease.isNotEmpty()) append("-").append(preRelease.joinToString("."))
    }

    companion object {
        private val PATTERN = Regex(
            """^v?(\d+)\.(\d+)\.(\d+)(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$""",
        )

        fun parse(text: String): SemVer? {
            val match = PATTERN.matchEntire(text.trim()) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: return null
            val patch = match.groupValues[3].toIntOrNull() ?: return null
            val pre = match.groupValues[4]
                .takeIf { it.isNotEmpty() }
                ?.split('.')
                ?.filter { it.isNotEmpty() }
                ?: emptyList()
            if (pre.any { it.any { ch -> !ch.isLetterOrDigit() && ch != '-' } }) return null
            return SemVer(major, minor, patch, pre)
        }
    }
}
