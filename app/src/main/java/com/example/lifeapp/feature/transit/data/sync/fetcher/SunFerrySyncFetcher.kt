package com.example.lifeapp.feature.transit.data.sync.fetcher

import androidx.room.withTransaction
import com.example.lifeapp.data.local.AppDatabase
import com.example.lifeapp.feature.transit.data.local.dao.TransitRouteDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitRouteStopDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitScheduleDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitStopDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitSyncStateDao
import com.example.lifeapp.feature.transit.data.local.entity.TransitFareEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitHeadwayTimetableEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteStopEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitStopEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitSyncStateEntity
import com.example.lifeapp.feature.transit.data.remote.sunferry.SunFerryApiService
import com.example.lifeapp.feature.transit.data.sync.OperatorSyncResult
import com.example.lifeapp.feature.transit.data.sync.PendingRetryPlan
import com.example.lifeapp.feature.transit.data.sync.SyncMode
import com.example.lifeapp.feature.transit.data.sync.TransitDatasets
import com.example.lifeapp.feature.transit.data.sync.TransitRetryPolicy
import com.example.lifeapp.feature.transit.data.sync.TransitSyncStatus
import com.example.lifeapp.feature.transit.data.sync.util.CsvParser
import com.example.lifeapp.feature.transit.data.sync.util.RateLimitedExecutor
import com.example.lifeapp.feature.transit.data.sync.util.TransitKeyUtils
import com.example.lifeapp.feature.transit.data.sync.util.trimmedOrEmpty
import com.example.lifeapp.feature.transit.data.sync.util.trimmedOrNull
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sync fetcher for Sun Ferry (`SUNFERRY`).
 *
 * Since Sun Ferry provides no route-list API, this fetcher seeds the 9 physical piers
 * (with separate Central Pier 5 `CE5` and Central Pier 6 `CE6`) and the 16 directional
 * routes from `SunFerry_ETA_API_Specification_and_Data_Dictionary.pdf`, then downloads
 * `_cht.csv` timetables and fare tables for all 5 route groups and maps documented codes
 * and labels to bilingual TC/EN text.
 *
 * Live CSV quirks handled:
 * - `central_muiwo` mixes 24-hour hours with `p.m.` (e.g. `22:00 p.m.`) and uses `00:30 a.m.`.
 * - `interislands` uses both `芝蔴灣` and `芝麻灣`, and em-dash `—` route pairs including
 *   multi-leg pairs (`坪洲—芝蔴灣`, `坪洲—長洲`).
 * - `northpoint_*` fare CSVs use header `收費` (no `(港幣)`) and `免費` for free fares.
 */
@Singleton
class SunFerrySyncFetcher @Inject constructor(
    private val apiService: SunFerryApiService,
    private val database: AppDatabase,
    private val routeDao: TransitRouteDao,
    private val stopDao: TransitStopDao,
    private val routeStopDao: TransitRouteStopDao,
    private val scheduleDao: TransitScheduleDao,
    private val syncStateDao: TransitSyncStateDao,
    private val rateLimitedExecutor: RateLimitedExecutor
) : OperatorSyncFetcher {

    override val operatorCode: String = OPERATOR_CODE

    override suspend fun sync(
        mode: SyncMode,
        syncStartAt: Long,
        onProgress: (String) -> Unit
    ): OperatorSyncResult {
        val prevRoutesState = syncStateDao.get(operatorCode, TransitDatasets.ROUTES)
        val prevStopsState = syncStateDao.get(operatorCode, TransitDatasets.STOPS)
        val prevRouteStopsState = syncStateDao.get(operatorCode, TransitDatasets.ROUTE_STOPS)
        val prevTimetablesState = syncStateDao.get(operatorCode, TransitDatasets.TIMETABLES)
        val prevFaresState = syncStateDao.get(operatorCode, TransitDatasets.FARES)

        markSyncing(TransitDatasets.ROUTES, prevRoutesState, syncStartAt)
        markSyncing(TransitDatasets.STOPS, prevStopsState, syncStartAt)
        markSyncing(TransitDatasets.ROUTE_STOPS, prevRouteStopsState, syncStartAt)
        markSyncing(TransitDatasets.TIMETABLES, prevTimetablesState, syncStartAt)
        markSyncing(TransitDatasets.FARES, prevFaresState, syncStartAt)

        return fetchAndCommit(
            syncStartAt = syncStartAt,
            isFinalRetry = false,
            seedStaticCatalog = true,
            timetableSlugsToFetch = ROUTE_SLUGS,
            fareSlugsToFetch = ROUTE_SLUGS,
            existingNonRetryableErrors = emptyMap(),
            prevRoutesState = prevRoutesState,
            prevStopsState = prevStopsState,
            prevRouteStopsState = prevRouteStopsState,
            prevTimetablesState = prevTimetablesState,
            prevFaresState = prevFaresState,
            onProgress = onProgress
        )
    }

    override suspend fun retryPending(
        plan: PendingRetryPlan,
        mode: SyncMode,
        onProgress: (String) -> Unit
    ): OperatorSyncResult? {
        if (plan !is PendingRetryPlan.SunFerry) return null
        return fetchAndCommit(
            syncStartAt = plan.syncStartAt,
            isFinalRetry = true,
            seedStaticCatalog = false,
            timetableSlugsToFetch = plan.failedTimetableSlugs.toList().sorted(),
            fareSlugsToFetch = plan.failedFareSlugs.toList().sorted(),
            existingNonRetryableErrors = plan.nonRetryableErrors,
            prevRoutesState = plan.prevRoutesState,
            prevStopsState = plan.prevStopsState,
            prevRouteStopsState = plan.prevRouteStopsState,
            prevTimetablesState = plan.prevTimetablesState,
            prevFaresState = plan.prevFaresState,
            onProgress = onProgress
        )
    }

    private suspend fun fetchAndCommit(
        syncStartAt: Long,
        isFinalRetry: Boolean,
        seedStaticCatalog: Boolean,
        timetableSlugsToFetch: List<String>,
        fareSlugsToFetch: List<String>,
        existingNonRetryableErrors: Map<String, String>,
        prevRoutesState: TransitSyncStateEntity?,
        prevStopsState: TransitSyncStateEntity?,
        prevRouteStopsState: TransitSyncStateEntity?,
        prevTimetablesState: TransitSyncStateEntity?,
        prevFaresState: TransitSyncStateEntity?,
        onProgress: (String) -> Unit
    ): OperatorSyncResult {
        val prefix = if (isFinalRetry) "重試新渡輪" else "新渡輪"
        val maxAttempts = if (isFinalRetry) FINAL_RETRY_ATTEMPTS else MAX_ATTEMPTS

        val loadedTimetables = mutableListOf<TransitHeadwayTimetableEntity>()
        val loadedFares = mutableListOf<TransitFareEntity>()
        val failedTimetableSlugs = linkedSetOf<String>()
        val failedFareSlugs = linkedSetOf<String>()
        val nonRetryableErrors = existingNonRetryableErrors.toMutableMap()
        val retryableErrorMessages = linkedMapOf<String, String>()

        var latestTimetableTs: String? = null
        var latestFareTs: String? = null

        for ((index, slug) in timetableSlugsToFetch.withIndex()) {
            onProgress("$prefix 班期 ${index + 1}/${timetableSlugsToFetch.size}")
            try {
                val response = rateLimitedExecutor.execute(
                    host = HOST,
                    maxConcurrency = MAX_CONCURRENCY,
                    maxAttempts = maxAttempts,
                    baseDelayMs = BASE_RETRY_DELAY_MS,
                    maxDelayMs = MAX_RETRY_DELAY_MS
                ) {
                    apiService.getTimetableCsv(slug)
                }
                if (response.isSuccessful) {
                    val rawCsv = response.body()?.use { it.string() }.orEmpty()
                    val lastModified = response.headers()["Last-Modified"].trimmedOrNull()
                    if (lastModified != null) latestTimetableTs = lastModified
                    if (rawCsv.isBlank()) {
                        failedTimetableSlugs += slug
                        retryableErrorMessages["tt:$slug"] = "CSV 為空"
                    } else {
                        loadedTimetables += parseTimetableCsv(rawCsv, slug, syncStartAt)
                    }
                } else {
                    response.errorBody()?.close()
                    val code = response.code()
                    val msg = "HTTP $code ${response.message()}".trim()
                    if (TransitRetryPolicy.isRetryableHttpCode(code)) {
                        failedTimetableSlugs += slug
                        retryableErrorMessages["tt:$slug"] = msg
                    } else {
                        nonRetryableErrors["tt:$slug"] = msg
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                nonRetryableErrors["tt:$slug"] = e.localizedMessage?.takeIf { it.isNotBlank() } ?: "CSV 格式異常"
            } catch (e: Exception) {
                val msg = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                failedTimetableSlugs += slug
                retryableErrorMessages["tt:$slug"] = msg
            }
        }

        for ((index, slug) in fareSlugsToFetch.withIndex()) {
            onProgress("$prefix 票價 ${index + 1}/${fareSlugsToFetch.size}")
            try {
                val response = rateLimitedExecutor.execute(
                    host = HOST,
                    maxConcurrency = MAX_CONCURRENCY,
                    maxAttempts = maxAttempts,
                    baseDelayMs = BASE_RETRY_DELAY_MS,
                    maxDelayMs = MAX_RETRY_DELAY_MS
                ) {
                    apiService.getFareTableCsv(slug)
                }
                if (response.isSuccessful) {
                    val rawCsv = response.body()?.use { it.string() }.orEmpty()
                    val lastModified = response.headers()["Last-Modified"].trimmedOrNull()
                    if (lastModified != null) latestFareTs = lastModified
                    if (rawCsv.isBlank()) {
                        failedFareSlugs += slug
                        retryableErrorMessages["fare:$slug"] = "CSV 為空"
                    } else {
                        loadedFares += parseFareTableCsv(rawCsv, slug, syncStartAt)
                    }
                } else {
                    response.errorBody()?.close()
                    val code = response.code()
                    val msg = "HTTP $code ${response.message()}".trim()
                    if (TransitRetryPolicy.isRetryableHttpCode(code)) {
                        failedFareSlugs += slug
                        retryableErrorMessages["fare:$slug"] = msg
                    } else {
                        nonRetryableErrors["fare:$slug"] = msg
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                nonRetryableErrors["fare:$slug"] = e.localizedMessage?.takeIf { it.isNotBlank() } ?: "CSV 格式異常"
            } catch (e: Exception) {
                val msg = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                failedFareSlugs += slug
                retryableErrorMessages["fare:$slug"] = msg
            }
        }

        onProgress("$prefix 寫入DB")
        var routeCount = prevRoutesState?.rowCount ?: 0
        var stopCount = prevStopsState?.rowCount ?: 0
        var routeStopCount = prevRouteStopsState?.rowCount ?: 0
        var timetableCount = prevTimetablesState?.rowCount ?: 0
        var fareCount = prevFaresState?.rowCount ?: 0
        val datasetErrors = mutableListOf<String>()

        val hasTtNonRetryable = nonRetryableErrors.keys.any { it.startsWith("tt:") }
        val hasFareNonRetryable = nonRetryableErrors.keys.any { it.startsWith("fare:") }

        database.withTransaction {
            if (seedStaticCatalog) {
                val seededStops = seedPiers(syncStartAt)
                val seededRoutes = seedRoutes(syncStartAt)
                val seededRouteStops = seedRouteStops(syncStartAt)

                stopDao.replaceOperatorStops(
                    operatorCode = operatorCode,
                    stops = seededStops,
                    cutoffSyncedAt = syncStartAt,
                    hardDeleteStale = false,
                    minKeepRatio = MIN_KEEP_RATIO,
                    chunkSize = CHUNK_SIZE
                )
                stopCount = seededStops.size
                saveSuccess(TransitDatasets.STOPS, syncStartAt, null, null, stopCount)

                routeDao.replaceOperatorRoutes(
                    operatorCode = operatorCode,
                    routes = seededRoutes,
                    cutoffSyncedAt = syncStartAt,
                    minKeepRatio = MIN_KEEP_RATIO,
                    chunkSize = CHUNK_SIZE
                )
                routeCount = seededRoutes.size
                saveSuccess(TransitDatasets.ROUTES, syncStartAt, null, null, routeCount)

                routeStopDao.replaceOperatorRouteStops(
                    operatorCode = operatorCode,
                    routeStops = seededRouteStops,
                    cutoffSyncedAt = syncStartAt,
                    minKeepRatio = MIN_KEEP_RATIO,
                    chunkSize = CHUNK_SIZE
                )
                routeStopCount = seededRouteStops.size
                saveSuccess(TransitDatasets.ROUTE_STOPS, syncStartAt, null, null, routeStopCount)
            }

            if (timetableSlugsToFetch.isNotEmpty()) {
                val ttComplete = failedTimetableSlugs.isEmpty() && !hasTtNonRetryable
                val prevCount = scheduleDao.countHeadwaysByOperator(operatorCode)
                if (loadedTimetables.isNotEmpty()) {
                    loadedTimetables.chunked(CHUNK_SIZE).forEach { scheduleDao.upsertHeadways(it) }
                }
                if (ttComplete) {
                    val syncedCount = scheduleDao.countHeadwaysSyncedSince(operatorCode, syncStartAt)
                    val meetsThreshold = prevCount == 0 ||
                        (syncedCount > 0 && syncedCount >= (prevCount * MIN_KEEP_RATIO).toInt())
                    if (meetsThreshold) {
                        scheduleDao.deleteStaleHeadways(operatorCode, syncStartAt)
                        timetableCount = syncedCount
                        saveSuccess(TransitDatasets.TIMETABLES, syncStartAt, latestTimetableTs, null, timetableCount)
                    } else {
                        val msg = "班期數量異常下降 ($syncedCount < 舊資料 50%)，已保留舊資料"
                        datasetErrors += "TIMETABLES: $msg"
                        saveFailed(TransitDatasets.TIMETABLES, prevTimetablesState, syncStartAt, msg)
                    }
                } else {
                    val msg = formatErrors(
                        retryableErrorMessages.filterKeys { it.startsWith("tt:") } +
                            nonRetryableErrors.filterKeys { it.startsWith("tt:") }
                    ).ifBlank { "班期下載失敗" }
                    datasetErrors += "TIMETABLES: $msg"
                    saveFailed(TransitDatasets.TIMETABLES, prevTimetablesState, syncStartAt, msg)
                }
            }

            if (fareSlugsToFetch.isNotEmpty()) {
                val fareComplete = failedFareSlugs.isEmpty() && !hasFareNonRetryable
                val prevCount = scheduleDao.countFaresByOperator(operatorCode)
                if (loadedFares.isNotEmpty()) {
                    loadedFares.chunked(CHUNK_SIZE).forEach { scheduleDao.upsertFares(it) }
                }
                if (fareComplete) {
                    val syncedCount = scheduleDao.countFaresSyncedSince(operatorCode, syncStartAt)
                    val meetsThreshold = prevCount == 0 ||
                        (syncedCount > 0 && syncedCount >= (prevCount * MIN_KEEP_RATIO).toInt())
                    if (meetsThreshold) {
                        scheduleDao.deleteStaleFares(operatorCode, syncStartAt)
                        fareCount = syncedCount
                        saveSuccess(TransitDatasets.FARES, syncStartAt, latestFareTs, null, fareCount)
                    } else {
                        val msg = "票價數量異常下降 ($syncedCount < 舊資料 50%)，已保留舊資料"
                        datasetErrors += "FARES: $msg"
                        saveFailed(TransitDatasets.FARES, prevFaresState, syncStartAt, msg)
                    }
                } else {
                    val msg = formatErrors(
                        retryableErrorMessages.filterKeys { it.startsWith("fare:") } +
                            nonRetryableErrors.filterKeys { it.startsWith("fare:") }
                    ).ifBlank { "票價下載失敗" }
                    datasetErrors += "FARES: $msg"
                    saveFailed(TransitDatasets.FARES, prevFaresState, syncStartAt, msg)
                }
            }
        }

        val hasRetryable = failedTimetableSlugs.isNotEmpty() || failedFareSlugs.isNotEmpty()
        val summary = "SUNFERRY: routes=$routeCount, stops=$stopCount, routeStops=$routeStopCount, timetables=$timetableCount, fares=$fareCount"
        return if (datasetErrors.isEmpty()) {
            OperatorSyncResult(
                operatorCode = operatorCode,
                succeeded = true,
                summary = summary,
                recoveredByRetry = isFinalRetry
            )
        } else {
            val retryPlan = if (!isFinalRetry && hasRetryable) {
                PendingRetryPlan.SunFerry(
                    syncStartAt = syncStartAt,
                    failedTimetableSlugs = failedTimetableSlugs,
                    failedFareSlugs = failedFareSlugs,
                    nonRetryableErrors = nonRetryableErrors,
                    prevRoutesState = prevRoutesState,
                    prevStopsState = prevStopsState,
                    prevRouteStopsState = prevRouteStopsState,
                    prevTimetablesState = prevTimetablesState,
                    prevFaresState = prevFaresState
                )
            } else null

            OperatorSyncResult(
                operatorCode = operatorCode,
                succeeded = false,
                summary = summary,
                errorMessage = datasetErrors.joinToString("; "),
                retryPlan = retryPlan,
                hasRetryableFailures = hasRetryable
            )
        }
    }

    private suspend fun markSyncing(
        dataset: String,
        previous: TransitSyncStateEntity?,
        attemptAt: Long
    ) {
        syncStateDao.upsert(
            TransitSyncStateEntity(
                operatorCode = operatorCode,
                dataset = dataset,
                status = TransitSyncStatus.SYNCING,
                lastSuccessAt = previous?.lastSuccessAt,
                lastAttemptAt = attemptAt,
                remoteTimestamp = previous?.remoteTimestamp,
                etag = previous?.etag,
                rowCount = previous?.rowCount ?: 0,
                lastError = previous?.lastError
            )
        )
    }

    private suspend fun saveSuccess(
        dataset: String,
        syncStartAt: Long,
        remoteTimestamp: String?,
        etag: String?,
        rowCount: Int
    ) {
        syncStateDao.upsert(
            TransitSyncStateEntity(
                operatorCode = operatorCode,
                dataset = dataset,
                status = TransitSyncStatus.SUCCESS,
                lastSuccessAt = syncStartAt,
                lastAttemptAt = syncStartAt,
                remoteTimestamp = remoteTimestamp,
                etag = etag,
                rowCount = rowCount,
                lastError = null
            )
        )
    }

    private suspend fun saveFailed(
        dataset: String,
        previous: TransitSyncStateEntity?,
        attemptAt: Long,
        error: String
    ) {
        syncStateDao.upsert(
            TransitSyncStateEntity(
                operatorCode = operatorCode,
                dataset = dataset,
                status = TransitSyncStatus.FAILED,
                lastSuccessAt = previous?.lastSuccessAt,
                lastAttemptAt = attemptAt,
                remoteTimestamp = previous?.remoteTimestamp,
                etag = previous?.etag,
                rowCount = previous?.rowCount ?: 0,
                lastError = error
            )
        )
    }

    private fun formatErrors(errors: Map<String, String>): String {
        if (errors.isEmpty()) return ""
        return errors.entries.sortedBy { it.key }.joinToString(", ") { (k, v) -> "$k($v)" }
    }

    companion object {
        const val OPERATOR_CODE = "SUNFERRY"
        private const val MODE_FERRY = "FERRY"
        private const val HOST = "www.sunferry.com.hk"
        private const val MAX_CONCURRENCY = 2
        private const val MAX_ATTEMPTS = 3
        private const val FINAL_RETRY_ATTEMPTS = 2
        private const val BASE_RETRY_DELAY_MS = 1_500L
        private const val MAX_RETRY_DELAY_MS = 10_000L
        private const val MIN_KEEP_RATIO = 0.5
        private const val CHUNK_SIZE = 500

        const val SLUG_CENTRAL_CHEUNGCHAU = "central_cheungchau"
        const val SLUG_CENTRAL_MUIWO = "central_muiwo"
        const val SLUG_INTERISLANDS = "interislands"
        const val SLUG_NORTHPOINT_HUNGHOM = "northpoint_hunghom"
        const val SLUG_NORTHPOINT_KOWLOONCITY = "northpoint_kowlooncity"

        val ROUTE_SLUGS: List<String> = listOf(
            SLUG_CENTRAL_CHEUNGCHAU,
            SLUG_CENTRAL_MUIWO,
            SLUG_INTERISLANDS,
            SLUG_NORTHPOINT_HUNGHOM,
            SLUG_NORTHPOINT_KOWLOONCITY
        )

        private data class PierSpec(
            val stopId: String,
            val nameTc: String,
            val nameEn: String,
            val locationTc: String,
            val locationEn: String
        )

        private data class RouteSpec(
            val routeCode: String,
            val bound: String,
            val apiBound: String,
            val origPierId: String,
            val destPierId: String,
            val descTc: String,
            val descEn: String
        )

        // Separate CE5 (Cheung Chau) and CE6 (Mui Wo) per confirmed design decision.
        private val PIER_SPECS: List<PierSpec> = listOf(
            PierSpec("CE5", "中環5號碼頭", "Central Pier 5", "民光街中環5號碼頭", "Central Pier No. 5 at Man Kwong Street"),
            PierSpec("CE6", "中環6號碼頭", "Central Pier 6", "民光街中環6號碼頭", "Central Pier No. 6 at Man Kwong Street"),
            PierSpec("CC", "長洲渡輪碼頭", "Cheung Chau Ferry Pier", "長洲新興海旁街", "San Hing Praya Street, Cheung Chau"),
            PierSpec("MW", "梅窩渡輪碼頭", "Mui Wo Ferry Pier", "大嶼山梅窩碼頭路", "Mui Wo Ferry Pier Road, Lantau Island"),
            PierSpec("PC", "坪洲渡輪碼頭", "Peng Chau Ferry Pier", "坪洲露坪街", "Lo Peng Street, Peng Chau"),
            PierSpec("CMW", "芝麻灣碼頭", "Chi Ma Wan Pier", "大嶼山芝麻灣", "Chi Ma Wan, Lantau Island"),
            PierSpec("NP", "北角（西）渡輪碼頭", "North Point (West) Ferry Pier", "北角渣華道海旁", "Harbour Parade, North Point"),
            PierSpec("HH", "紅磡（北）渡輪碼頭", "Hung Hom (North) Ferry Pier", "紅磡華信街", "Wa Shun Street, Hung Hom"),
            PierSpec("KC", "九龍城渡輪碼頭", "Kowloon City Ferry Pier", "九龍城新碼頭街", "San Ma Tau Street, Kowloon City")
        )

        private val PIER_BY_ID: Map<String, PierSpec> = PIER_SPECS.associateBy { it.stopId }

        private val ROUTE_SPECS: List<RouteSpec> = listOf(
            RouteSpec("CECC", "O", "outbound", "CE5", "CC", "中環 - 長洲", "Central to Cheung Chau"),
            RouteSpec("CCCE", "I", "inbound", "CC", "CE5", "長洲 - 中環", "Cheung Chau to Central"),
            RouteSpec("CEMW", "O", "outbound", "CE6", "MW", "中環 - 梅窩", "Central to Mui Wo"),
            RouteSpec("MWCE", "I", "inbound", "MW", "CE6", "梅窩 - 中環", "Mui Wo to Central"),
            RouteSpec("NPHH", "O", "outbound", "NP", "HH", "北角 - 紅磡", "North Point to Hung Hom"),
            RouteSpec("HHNP", "I", "inbound", "HH", "NP", "紅磡 - 北角", "Hung Hom to North Point"),
            RouteSpec("NPKC", "O", "outbound", "NP", "KC", "北角 - 九龍城", "North Point to Kowloon City"),
            RouteSpec("KCNP", "I", "inbound", "KC", "NP", "九龍城 - 北角", "Kowloon City to North Point"),
            RouteSpec("IIPECMUW", "O", "outbound", "PC", "MW", "橫水渡 - (坪洲-梅窩)", "Inter Islands (Peng Chau - Mui Wo)"),
            RouteSpec("IIMUWPEC", "I", "inbound", "MW", "PC", "橫水渡 - (梅窩-坪洲)", "Inter Islands (Mui Wo - Peng Chau)"),
            RouteSpec("IIMUWCMW", "O", "outbound", "MW", "CMW", "橫水渡 - (梅窩-芝麻灣)", "Inter Islands (Mui Wo - Chi Ma Wan)"),
            RouteSpec("IICMWMUW", "I", "inbound", "CMW", "MW", "橫水渡 - (芝麻灣-梅窩)", "Inter Islands (Chi Ma Wan - Mui Wo)"),
            RouteSpec("IICMWCHC", "O", "outbound", "CMW", "CC", "橫水渡 - (芝麻灣-長洲)", "Inter Islands (Chi Ma Wan - Cheung Chau)"),
            RouteSpec("IICHCCMW", "I", "inbound", "CC", "CMW", "橫水渡 - (長洲-芝麻灣)", "Inter Islands (Cheung Chau - Chi Ma Wan)"),
            RouteSpec("IICHCMUW", "O", "outbound", "CC", "MW", "橫水渡 - (長洲-梅窩)", "Inter Islands (Cheung Chau - Mui Wo)"),
            RouteSpec("IIMUWCHC", "I", "inbound", "MW", "CC", "橫水渡 - (梅窩-長洲)", "Inter Islands (Mui Wo - Cheung Chau)")
        )

        private val DIRECTION_TO_ROUTE_CODE: Map<String, String> = mapOf(
            "中環至長洲" to "CECC",
            "長洲至中環" to "CCCE",
            "中環至梅窩" to "CEMW",
            "梅窩至中環" to "MWCE",
            "北角至紅磡" to "NPHH",
            "紅磡至北角" to "HHNP",
            "北角至九龍城" to "NPKC",
            "九龍城至北角" to "KCNP",
            "坪洲至梅窩" to "IIPECMUW",
            "梅窩至坪洲" to "IIMUWPEC",
            "梅窩至芝麻灣" to "IIMUWCMW",
            "芝麻灣至梅窩" to "IICMWMUW",
            "芝麻灣至長洲" to "IICMWCHC",
            "長洲至芝麻灣" to "IICHCCMW",
            "長洲至梅窩" to "IICHCMUW",
            "梅窩至長洲" to "IIMUWCHC"
        )

        private val ROUTE_SPEC_BY_CODE: Map<String, RouteSpec> = ROUTE_SPECS.associateBy { it.routeCode }

        private val SLUG_CANONICAL_FARE_ROUTE: Map<String, String> = mapOf(
            SLUG_CENTRAL_CHEUNGCHAU to "CECC",
            SLUG_CENTRAL_MUIWO to "CEMW",
            SLUG_NORTHPOINT_HUNGHOM to "NPHH",
            SLUG_NORTHPOINT_KOWLOONCITY to "NPKC"
        )

        // Inter Islands fare CSV covers 6 bidirectional pairs (including multi-leg PC-CMW & PC-CC).
        private val INTERISLANDS_FARE_PAIR_MAP: Map<String, Triple<String, String, String>> = mapOf(
            "坪洲—梅窩" to Triple("IIPECMUW", "坪洲 ↔ 梅窩", "Peng Chau - Mui Wo"),
            "坪洲—芝麻灣" to Triple("IIPECCMW", "坪洲 ↔ 芝麻灣", "Peng Chau - Chi Ma Wan"),
            "坪洲—長洲" to Triple("IIPECCHC", "坪洲 ↔ 長洲", "Peng Chau - Cheung Chau"),
            "梅窩—芝麻灣" to Triple("IIMUWCMW", "梅窩 ↔ 芝麻灣", "Mui Wo - Chi Ma Wan"),
            "梅窩—長洲" to Triple("IIMUWCHC", "梅窩 ↔ 長洲", "Mui Wo - Cheung Chau"),
            "芝麻灣—長洲" to Triple("IICMWCHC", "芝麻灣 ↔ 長洲", "Chi Ma Wan - Cheung Chau")
        )

        private val TIMETABLE_REMARKS_BY_SLUG: Map<String, Map<String, Pair<String, String>>> = mapOf(
            SLUG_CENTRAL_CHEUNGCHAU to mapOf(
                "1" to ("普通渡輪及可載貨" to "Ordinary ferry service and freight service is allowed"),
                "2" to ("只於星期一至五服務（公眾假期除外）" to "Trip operated on Mondays to Fridays only (except public holidays)"),
                "3" to ("普通渡輪及可載貨，只於星期六服務（公眾假期除外）" to "Ordinary ferry service and freight service is allowed and trip operated on Saturdays only (except public holidays)"),
                "4" to ("普通渡輪及可載貨，只於星期一至五服務（公眾假期除外）" to "Ordinary ferry service and freight service is allowed and trip operated on Mondays to Fridays only (except public holidays)")
            ),
            SLUG_CENTRAL_MUIWO to mapOf(
                "1" to ("普通渡輪及可載貨" to "Ordinary ferry service and freight service is allowed"),
                "2" to ("普通渡輪及可載貨，經坪洲只限落客" to "Ordinary ferry service and freight service is allowed and via Peng Chau for alighting passengers only"),
                "3" to ("只於星期六服務及可載貨（公眾假期除外）" to "Trip operated on Saturdays only and freight service is allowed (except public holidays)")
            ),
            SLUG_INTERISLANDS to mapOf(
                "1" to ("終點站為坪洲" to "Service terminated at Peng Chau"),
                "2" to ("終點站為梅窩" to "Service terminated at Mui Wo"),
                "3" to ("終點站為長洲" to "Service terminated at Cheung Chau")
            ),
            SLUG_NORTHPOINT_HUNGHOM to mapOf(
                "1" to ("只於星期一至五服務（公眾假期除外）" to "The sailings are operated on Mondays to Fridays (except public holidays) only")
            ),
            SLUG_NORTHPOINT_KOWLOONCITY to mapOf(
                "1" to ("只於星期一至五服務（公眾假期除外）" to "The sailings are operated on Mondays to Fridays (except public holidays) only")
            )
        )

        private val FARE_REMARKS_BY_SLUG: Map<String, Map<String, Pair<String, String>>> = mapOf(
            SLUG_CENTRAL_CHEUNGCHAU to mapOf(
                "1" to ("首程須由長洲出發" to "The first trip must start from Cheung Chau")
            ),
            SLUG_CENTRAL_MUIWO to mapOf(
                "1" to ("首程須由梅窩出發" to "The first trip must start from Mui Wo")
            ),
            SLUG_NORTHPOINT_HUNGHOM to mapOf(
                "1" to (
                    "身高95厘米或以上乘客視作3歲或以上（出示身份證明文件除外）" to
                        "A passenger whose height is 95 cm or above is treated as aged 3 or above unless proven otherwise"
                    ),
                "2" to (
                    "月票持有人可無限次乘搭「北角—九龍城」及「北角—紅磡」航線" to
                        "Monthly ticket holders may take unlimited rides on North Point - Kowloon City and North Point - Hung Hom"
                    )
            ),
            SLUG_NORTHPOINT_KOWLOONCITY to mapOf(
                "1" to (
                    "身高95厘米或以上乘客視作3歲或以上（出示身份證明文件除外）" to
                        "A passenger whose height is 95 cm or above is treated as aged 3 or above unless proven otherwise"
                    ),
                "2" to (
                    "月票持有人可無限次乘搭「北角—九龍城」及「北角—紅磡」航線" to
                        "Monthly ticket holders may take unlimited rides on North Point - Kowloon City and North Point - Hung Hom"
                    )
            )
        )

        private val TIME_12_OR_24_REGEX = Regex("""(\d{1,2}):(\d{2})(?:\s*([ap])\.?m\.?)?""", RegexOption.IGNORE_CASE)

        internal fun seedPiers(syncStartAt: Long): List<TransitStopEntity> =
            PIER_SPECS.map { spec ->
                TransitStopEntity(
                    operatorCode = OPERATOR_CODE,
                    stopId = spec.stopId,
                    stopCode = null,
                    mode = MODE_FERRY,
                    nameTc = spec.nameTc,
                    nameEn = spec.nameEn,
                    locationTc = spec.locationTc,
                    locationEn = spec.locationEn,
                    lat = null,
                    lng = null,
                    enabled = true,
                    remarksTc = null,
                    remarksEn = null,
                    sourceTimestamp = null,
                    syncedAt = syncStartAt
                )
            }

        internal fun seedRoutes(syncStartAt: Long): List<TransitRouteEntity> =
            ROUTE_SPECS.map { spec ->
                val orig = PIER_BY_ID.getValue(spec.origPierId)
                val dest = PIER_BY_ID.getValue(spec.destPierId)
                TransitRouteEntity(
                    operatorCode = OPERATOR_CODE,
                    routeNo = spec.routeCode,
                    bound = spec.bound,
                    serviceType = spec.routeCode,
                    mode = MODE_FERRY,
                    region = null,
                    apiRouteId = spec.routeCode,
                    apiBound = spec.apiBound,
                    lineRef = null,
                    origTc = orig.nameTc,
                    origEn = orig.nameEn,
                    destTc = dest.nameTc,
                    destEn = dest.nameEn,
                    descTc = spec.descTc,
                    descEn = spec.descEn,
                    remarksTc = null,
                    remarksEn = null,
                    isCircular = false,
                    isOvernight = false,
                    isSpecial = false,
                    searchKey = TransitKeyUtils.buildSearchKey(spec.routeCode),
                    sortKey = TransitKeyUtils.buildSortKey(spec.routeCode),
                    sourceTimestamp = null,
                    syncedAt = syncStartAt
                )
            }

        internal fun seedRouteStops(syncStartAt: Long): List<TransitRouteStopEntity> =
            ROUTE_SPECS.flatMap { spec ->
                listOf(
                    TransitRouteStopEntity(
                        operatorCode = OPERATOR_CODE,
                        routeNo = spec.routeCode,
                        bound = spec.bound,
                        serviceType = spec.routeCode,
                        seq = 1,
                        stopId = spec.origPierId,
                        syncedAt = syncStartAt
                    ),
                    TransitRouteStopEntity(
                        operatorCode = OPERATOR_CODE,
                        routeNo = spec.routeCode,
                        bound = spec.bound,
                        serviceType = spec.routeCode,
                        seq = 2,
                        stopId = spec.destPierId,
                        syncedAt = syncStartAt
                    )
                )
            }

        /**
         * Normalizes Sun Ferry `_cht.csv` time strings to 24-hour `HH:mm`.
         * Handles live quirks:
         * - `12:30 a.m.` -> `00:30`
         * - `00:30 a.m.` -> `00:30`
         * - `22:00 p.m.` -> `22:00` (does NOT double-add 12 when hour >= 12)
         */
        internal fun normalizeTimeTo24h(raw: String): String? {
            val match = TIME_12_OR_24_REGEX.find(raw.trim()) ?: return null
            var hour = match.groupValues[1].toIntOrNull() ?: return null
            val minute = match.groupValues[2].toIntOrNull() ?: return null
            val meridiem = match.groupValues[3].lowercase()
            when (meridiem) {
                "a" -> if (hour == 12) hour = 0
                "p" -> if (hour in 1..11) hour += 12
            }
            if (hour !in 0..23 || minute !in 0..59) return null
            return "%02d:%02d".format(hour, minute)
        }

        private fun normalizeChiMaWan(text: String): String =
            text.replace("芝蔴灣", "芝麻灣").replace(" ", "").trim()

        internal fun mapServiceDayToSchedule(rawDay: String): Triple<String, Int, Boolean> {
            val clean = rawDay.trim()
            return when {
                clean.contains("一至六") -> Triple("MON_SAT", 0b0111111, false)
                clean.contains("一至五") -> Triple("MON_FRI", 0b0011111, false)
                clean.contains("星期六") && clean.contains("星期日") -> Triple("SAT_SUN_PH", 0b1100000, true)
                clean.contains("星期六") -> Triple("SAT", 0b0100000, false)
                clean.contains("星期日") || clean.contains("公眾假期") -> Triple("SUN_PH", 0b1000000, true)
                clean.contains("每天") || clean.contains("一至日") -> Triple("DAILY", 0b1111111, true)
                else -> Triple("ALL", 0b1111111, true)
            }
        }

        internal fun mapServiceDayToFareCategory(rawDay: String?): String {
            val clean = rawDay?.trim().orEmpty()
            return when {
                clean.isEmpty() || clean.contains("每天") || clean.contains("一至日") -> "ALL"
                clean.contains("一至六") -> "MON_SAT"
                clean.contains("一至五") -> "MON_FRI"
                clean.contains("星期日") || clean.contains("公眾假期") -> "SUN_PH"
                else -> "ALL"
            }
        }

        internal fun mapPassengerType(rawTc: String): Pair<String, String> {
            val clean = rawTc.trim()
            return when {
                clean.startsWith("單程") && clean.contains("成人") -> "adult" to "Single - Adult"
                clean.startsWith("單程") && clean.contains("3歲以下") -> "child_under_3" to "Single - Child under 3 (accompanied by adult)"
                clean.startsWith("單程") && clean.contains("小童") -> "child" to "Single - Child (aged 3 to under 12)"
                clean.startsWith("單程") && clean.contains("65歲") -> "elderly" to "Single - Elderly (aged 65 or above)"
                clean.startsWith("單程") && clean.contains("殘疾") -> "disabled" to "Single - Person with Disabilities"
                clean.startsWith("假日來回票") && clean.contains("成人") -> "holiday_return_adult" to "Holiday Return - Adult"
                clean.startsWith("假日來回票") && clean.contains("3歲以下") -> "holiday_return_child_under_3" to "Holiday Return - Child under 3 (accompanied by adult)"
                clean.startsWith("假日來回票") && clean.contains("小童") -> "holiday_return_child" to "Holiday Return - Child (aged 3 to under 12)"
                clean.startsWith("假日來回票") && clean.contains("65歲") -> "holiday_return_elderly" to "Holiday Return - Elderly (aged 65 or above)"
                clean.startsWith("假日來回票") && clean.contains("殘疾") -> "holiday_return_disabled" to "Holiday Return - Person with Disabilities"
                clean.contains("學生月票") -> "student_monthly_ticket" to "Student Monthly Ticket"
                clean.contains("月票") -> "monthly_ticket" to "Monthly Ticket"
                clean.contains("六程") -> "multi_ride_6" to "Multi-ride Ticket (6 trips)"
                clean.contains("十二程") -> "multi_ride_12" to "Multi-ride Ticket (12 trips)"
                clean.contains("二十程") -> "multi_ride_20" to "Multi-ride Ticket (20 trips)"
                clean.contains("單車") -> "bicycle" to "Bicycle"
                clean.contains("貨物") -> "freight" to "Freight (per cubic meter)"
                else -> clean.replace(" ", "_") to clean
            }
        }

        internal fun mapFerryType(rawTc: String?): Pair<String, String> {
            val clean = rawTc?.trim().orEmpty()
            return when {
                clean.isEmpty() -> "ALL" to ""
                clean.contains("豪華") -> "ORDINARY_DELUXE" to "Ordinary Ferry - Deluxe Class"
                clean.contains("普通客位") -> "ORDINARY" to "Ordinary Ferry - Ordinary Class"
                clean.contains("普通船") -> "ORDINARY" to "Ordinary Ferry"
                clean.contains("高速船") -> "FAST" to "Fast Ferry"
                else -> "ALL" to clean
            }
        }

        internal fun parseTimetableCsv(
            rawCsv: String,
            slug: String,
            syncStartAt: Long
        ): List<TransitHeadwayTimetableEntity> {
            val rows = CsvParser.parse(rawCsv)
            if (rows.size < 2) {
                throw IllegalArgumentException("SunFerry timetable ($slug) CSV 無資料")
            }
            val headers = rows.first().map { it.trim() }
            val dirIdx = headers.indexOfFirst { it.contains("方向") }.takeIf { it >= 0 } ?: 0
            val dayIdx = headers.indexOfFirst { it.contains("服務日子") }.takeIf { it >= 0 } ?: 1
            val timeIdx = headers.indexOfFirst { it.contains("服務時段") }.takeIf { it >= 0 } ?: 2
            val rmkIdx = headers.indexOfFirst { it.contains("備註") }.takeIf { it >= 0 } ?: 3

            val remarkDict = TIMETABLE_REMARKS_BY_SLUG[slug].orEmpty()
            val seqCounters = mutableMapOf<String, Int>()
            val entries = mutableListOf<TransitHeadwayTimetableEntity>()

            for (row in rows.drop(1)) {
                val rawDir = normalizeChiMaWan(row.getOrNull(dirIdx).orEmpty())
                val routeCode = DIRECTION_TO_ROUTE_CODE[rawDir] ?: continue
                val spec = ROUTE_SPEC_BY_CODE[routeCode] ?: continue
                val startTime = normalizeTimeTo24h(row.getOrNull(timeIdx).orEmpty()) ?: continue
                val (scheduleType, weekdayMask, isPh) = mapServiceDayToSchedule(row.getOrNull(dayIdx).orEmpty())

                val rawRmk = row.getOrNull(rmkIdx).trimmedOrNull()
                val mappedRmk = rawRmk?.let { remarkDict[it] }
                val rmkTc = mappedRmk?.first ?: rawRmk
                val rmkEn = mappedRmk?.second ?: rawRmk

                val seqKey = "$routeCode|${spec.bound}|$scheduleType"
                val seq = (seqCounters[seqKey] ?: 0) + 1
                seqCounters[seqKey] = seq

                entries += TransitHeadwayTimetableEntity(
                    operatorCode = OPERATOR_CODE,
                    routeNo = routeCode,
                    bound = spec.bound,
                    serviceType = routeCode,
                    scheduleType = scheduleType,
                    entrySeq = seq,
                    weekdayMask = weekdayMask,
                    isPublicHoliday = isPh,
                    startTime = startTime,
                    endTime = null,
                    freqMin = null,
                    freqMax = null,
                    remarksTc = rmkTc,
                    remarksEn = rmkEn,
                    syncedAt = syncStartAt
                )
            }
            return entries
        }

        private fun parseFarePrice(raw: String?): Pair<Double, Boolean>? {
            val s = raw?.trim().orEmpty()
            if (s.isEmpty() || s == "-" || s == "--") return null
            if (s.contains("免費") || s.contains("free", ignoreCase = true)) {
                return 0.0 to true
            }
            val numeric = s.replace("$", "").replace(",", "").trim().toDoubleOrNull() ?: return null
            return numeric to false
        }

        private fun joinParts(vararg parts: String?): String? =
            parts.mapNotNull { it?.trim()?.takeIf { s -> s.isNotEmpty() } }
                .distinct()
                .joinToString("；")
                .ifEmpty { null }

        internal fun parseFareTableCsv(
            rawCsv: String,
            slug: String,
            syncStartAt: Long
        ): List<TransitFareEntity> {
            val rows = CsvParser.parse(rawCsv)
            if (rows.size < 2) {
                throw IllegalArgumentException("SunFerry fare ($slug) CSV 無資料")
            }
            val headers = rows.first().map { it.trim() }
            val routePairIdx = headers.indexOfFirst { it.contains("航線") }
            val passengerIdx = headers.indexOfFirst { it.contains("乘客") }.takeIf { it >= 0 } ?: 0
            val dayIdx = headers.indexOfFirst { it.contains("服務日子") }
            val ferryTypeIdx = headers.indexOfFirst { it.contains("服務性質") }
            val fareIdx = headers.indexOfFirst { it.contains("收費") }.takeIf { it >= 0 } ?: -1
            val rmkIdx = headers.indexOfFirst { it.contains("備註") }

            if (fareIdx == -1) {
                throw IllegalArgumentException("SunFerry fare ($slug) CSV 缺少收費欄位")
            }

            val remarkDict = FARE_REMARKS_BY_SLUG[slug].orEmpty()
            val entries = mutableListOf<TransitFareEntity>()

            for (row in rows.drop(1)) {
                val (fareHkd, isFree) = parseFarePrice(row.getOrNull(fareIdx)) ?: continue
                val rawPassenger = row.getOrNull(passengerIdx).trimmedOrEmpty()
                if (rawPassenger.isEmpty()) continue

                val (passengerType, passengerEn) = mapPassengerType(rawPassenger)
                val dayCategory = if (dayIdx >= 0) mapServiceDayToFareCategory(row.getOrNull(dayIdx)) else "ALL"
                val rawFerryType = if (ferryTypeIdx >= 0) row.getOrNull(ferryTypeIdx) else null
                val (ferryType, ferryTypeEn) = mapFerryType(rawFerryType)

                val rawRmk = if (rmkIdx >= 0) row.getOrNull(rmkIdx).trimmedOrNull() else null
                val mappedRmk = rawRmk?.let { remarkDict[it] }

                val routeCode: String
                val pairTc: String?
                val pairEn: String?
                if (routePairIdx >= 0) {
                    val normPair = normalizeChiMaWan(row.getOrNull(routePairIdx).orEmpty())
                    val mappedPair = INTERISLANDS_FARE_PAIR_MAP[normPair]
                    if (mappedPair != null) {
                        routeCode = mappedPair.first
                        pairTc = mappedPair.second
                        pairEn = mappedPair.third
                    } else {
                        routeCode = "II"
                        pairTc = row.getOrNull(routePairIdx).trimmedOrNull()
                        pairEn = pairTc
                    }
                } else {
                    routeCode = SLUG_CANONICAL_FARE_ROUTE[slug] ?: slug.uppercase()
                    pairTc = null
                    pairEn = null
                }

                val remarkTc = joinParts(
                    pairTc,
                    rawPassenger,
                    rawFerryType.trimmedOrNull(),
                    if (isFree) "免費" else null,
                    mappedRmk?.first ?: rawRmk
                )
                val remarkEn = joinParts(
                    pairEn,
                    passengerEn,
                    ferryTypeEn.ifEmpty { null },
                    if (isFree) "Free" else null,
                    mappedRmk?.second ?: rawRmk
                )

                entries += TransitFareEntity(
                    operatorCode = OPERATOR_CODE,
                    routeNo = routeCode,
                    bound = "ALL",
                    serviceType = routeCode,
                    passengerType = passengerType,
                    ferryType = ferryType,
                    dayCategory = dayCategory,
                    fareHkd = fareHkd,
                    remarksTc = remarkTc,
                    remarksEn = remarkEn,
                    syncedAt = syncStartAt
                )
            }

            return entries.distinctBy {
                "${it.routeNo}|${it.bound}|${it.serviceType}|${it.passengerType}|${it.ferryType}|${it.dayCategory}"
            }
        }
    }
}
