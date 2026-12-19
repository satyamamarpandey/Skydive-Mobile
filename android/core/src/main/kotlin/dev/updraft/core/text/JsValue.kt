package dev.updraft.core.text

import java.math.BigDecimal
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/*
 * What JavaScript does with a loosely typed value, for the places where the ports read data that the PWA read from plain
 * objects (an element row, a stored policy, a catalog). The typed API of the core never needs these; the decoders do.
 */

/** `typeof v === 'string' ? v : undefined`. */
internal fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

/** `v === true`. */
internal fun JsonElement?.isTrue(): Boolean = this is JsonPrimitive && !isString && booleanOrNull == true

/** `v === false`. */
internal fun JsonElement?.isFalse(): Boolean = this is JsonPrimitive && !isString && booleanOrNull == false

/** JavaScript truthiness of a JSON value (`!!v`). */
internal fun JsonElement?.isTruthy(): Boolean = when (this) {
    null, JsonNull -> false
    is JsonPrimitive -> when {
        isString -> content.isNotEmpty()
        booleanOrNull != null -> booleanOrNull == true
        else -> doubleOrNull?.let { it != 0.0 && !it.isNaN() } ?: true
    }
    is JsonArray, is JsonObject -> true
}

/** `String(v)` for a primitive, null when the value is missing or `null` (the callers pick `undefined`, `''`, ...). */
internal fun JsonElement?.jsString(): String? = when (this) {
    null, JsonNull -> null
    is JsonPrimitive -> if (isString) content else doubleOrNull?.let { jsNumberToString(it) } ?: content
    else -> null
}

/** A JSON number, or null when the value is not a finite number. */
internal fun JsonElement?.finiteNumber(): Double? =
    (this as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }

/** `Number.prototype.toString` for the numbers the ports print (`Tap at ${x}, ${y}`). */
fun jsNumberToString(d: Double): String {
    if (d.isNaN()) return "NaN"
    if (d.isInfinite()) return if (d > 0) "Infinity" else "-Infinity"
    if (d == 0.0) return "0"
    val abs = Math.abs(d)
    val bd = BigDecimal(d.toString()).stripTrailingZeros()
    if (abs >= 1e-6 && abs < 1e21) return bd.toPlainString()
    // Exponent form: digits "d.ddd" and "e+N" / "e-N".
    val digits = bd.unscaledValue().abs().toString()
    val exp = digits.length - 1 - bd.scale()
    val mantissa = if (digits.length == 1) digits else digits[0] + "." + digits.substring(1)
    return (if (d < 0) "-" else "") + mantissa + "e" + (if (exp >= 0) "+" else "-") + Math.abs(exp)
}

/** `String(n)` for a nullable number as a template literal shows it: a missing value is `undefined`. */
internal fun jsNum(d: Double?): String = if (d == null) "undefined" else jsNumberToString(d)
