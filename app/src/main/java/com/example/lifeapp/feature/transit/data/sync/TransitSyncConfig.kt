package com.example.lifeapp.feature.transit.data.sync

/**
 * Single source of truth for cumulative operator rollout during development.
 * - Round 1: listOf("KMB")
 * - Round 2: listOf("KMB", "CTB")
 * - Round 3+: append NLB, GMB, MTRB, MTR, LRT, HKKF, SUNFERRY one by one
 */
object TransitSyncConfig {
    val enabledOperators: List<String> = listOf(
        "KMB",
        "CTB",
        "NLB",
        "GMB",
        "MTRB",
        "MTR",
        "LRT",
        "HKKF",
        "SUNFERRY"
    )
}
