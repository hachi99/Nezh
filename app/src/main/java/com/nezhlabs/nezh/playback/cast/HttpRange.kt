package com.nezhlabs.nezh.playback.cast

/**
 * Cast delivery (stage6r-b1-design.md §7.1). What a request's Range header asks of a resource of
 * [size] bytes (null: unknown). Only one byte range is honoured; anything else is served whole.
 */
internal sealed interface RangeRequest {
    /** No usable Range: the whole resource (200). */
    data object Whole : RangeRequest

    /** Bytes [first]..[last], inclusive (206). */
    data class Part(val first: Long, val last: Long) : RangeRequest {
        val length: Long get() = last - first + 1
    }

    /** A range that starts past the end (416). */
    data object Unsatisfiable : RangeRequest

    companion object {
        /**
         * [header] is the raw Range value ("bytes=0-", "bytes=100-199", "bytes=-500"). With an
         * unknown [size] no range can be checked or served: the whole resource. Several ranges,
         * other units or malformed values: the whole resource too (RFC 9110 lets a server ignore
         * Range).
         */
        fun parse(header: String?, size: Long?): RangeRequest {
            if (header == null || size == null || size <= 0) return Whole
            val spec = header.trim()
            if (!spec.startsWith("bytes=", ignoreCase = true)) return Whole
            val ranges = spec.substring(6).trim()
            if (ranges.contains(',')) return Whole
            val dash = ranges.indexOf('-')
            if (dash < 0) return Whole
            val from = ranges.substring(0, dash).trim()
            val to = ranges.substring(dash + 1).trim()
            if (from.isEmpty()) {
                // Suffix: the last N bytes.
                val n = to.toLongOrNull()?.takeIf { it > 0 } ?: return Whole
                return Part(maxOf(0, size - n), size - 1)
            }
            val first = from.toLongOrNull()?.takeIf { it >= 0 } ?: return Whole
            if (first >= size) return Unsatisfiable
            val last = if (to.isEmpty()) size - 1 else (to.toLongOrNull() ?: return Whole)
            if (last < first) return Whole
            return Part(first, minOf(last, size - 1))
        }
    }
}
