package dev.updraft.core.account

/** Hexadecimal text of bytes, without a format string (so that no locale is involved). */
object Hex {
    private const val LOWER = "0123456789abcdef"
    private const val UPPER = "0123456789ABCDEF"

    fun encode(bytes: ByteArray, upper: Boolean = false): String {
        val digits = if (upper) UPPER else LOWER
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            sb.append(digits[v shr 4]).append(digits[v and 0xf])
        }
        return sb.toString()
    }
}
