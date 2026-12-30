package com.example.lifeapp.feature.transit.data.sync.util

import com.google.gson.JsonElement

/**
 * Lenient JSON helpers for HK open-data APIs that mix JSON numbers and strings
 * (e.g., KMB `lat`/`long`, NLB `latitude`/`longitude`/`fare`) or include stray whitespace.
 */
fun JsonElement?.asDoubleOrNullLenient(): Double? {
    if (this == null || isJsonNull || !isJsonPrimitive) return null
    val primitive = asJsonPrimitive
    return when {
        primitive.isNumber -> primitive.asNumber.toDouble()
        primitive.isString -> primitive.asString.trim().toDoubleOrNull()
        else -> null
    }
}

fun JsonElement?.asIntOrNullLenient(): Int? {
    if (this == null || isJsonNull || !isJsonPrimitive) return null
    val primitive = asJsonPrimitive
    return when {
        primitive.isNumber -> primitive.asNumber.toInt()
        primitive.isString -> primitive.asString.trim().let { raw ->
            raw.toIntOrNull() ?: raw.toDoubleOrNull()?.toInt()
        }
        else -> null
    }
}

fun JsonElement?.asIdStringOrNullLenient(): String? {
    if (this == null || isJsonNull || !isJsonPrimitive) return null
    val primitive = asJsonPrimitive
    return when {
        primitive.isString -> primitive.asString.trim().takeIf { it.isNotEmpty() }
        primitive.isNumber -> {
            val raw = primitive.asString.trim()
            val asDouble = raw.toDoubleOrNull()
            if (asDouble != null && asDouble % 1.0 == 0.0 && raw.contains('.')) {
                asDouble.toLong().toString()
            } else {
                raw.takeIf { it.isNotEmpty() }
            }
        }
        else -> null
    }
}

fun String?.trimmedOrEmpty(): String = this?.trim().orEmpty()

fun String?.trimmedOrNull(): String? = this?.trim()?.takeIf { it.isNotEmpty() }
