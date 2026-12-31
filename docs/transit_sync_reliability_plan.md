# Transit Sync Reliability — Background Execution & Targeted Retry Plan

## Goal Description
Make the **Transit** sub-app catalog sync (API → Room DB) resilient when the network is slow, flaky, rate-limited, or when the user switches to another app mid-refresh.

### Direct Answers to Your Questions

1. **Why does the sync seem to "pause" when switching to another app and "resume" when returning?**
   - In code, `TransitSyncManager` already runs on an application-scoped `CoroutineScope(SupervisorJob() + Dispatchers.IO)` — it is **not** explicitly cancelled by Compose or navigation.
   - However, **two real issues** create the pause/break behavior:
     1. **UI updates pause on backgrounding:** `TransitScreen` uses `collectAsStateWithLifecycle()`, so the top-bar progress label freezes while the app is backgrounded and jumps forward when you return.
     2. **Android genuinely throttles, freezes, or kills backgrounded work:** Because sync runs in a bare coroutine with **no `WorkManager` job and no Foreground Service (`dataSync`)**, Android 12+ (and aggressive OEM battery managers) can freeze the cached process, stall/reset in-flight OkHttp sockets, or kill the app process outright — leaving `transit_sync_state.status` stuck at `SYNCING` and losing in-memory progress.

2. **Should we move the process into the background properly?**
   - **Yes.** Run sync inside a **`WorkManager` `CoroutineWorker` (`@HiltWorker`)** promoted to a **Foreground Service (`foregroundServiceType="dataSync"`)** via `setForeground(...)` for manual refreshes.
   - This project already has `androidx.work.runtime.ktx`, `androidx.hilt.work`, `HiltWorkerFactory` in `LifeApplication.kt`, and `WorkManagerInitializer` disabled in `AndroidManifest.xml` — so no new Gradle dependencies are required.
   - Benefits: prevents Android from freezing/killing the sync when you switch apps, shows live progress in the notification shade, respects `NetworkType.CONNECTED` constraints, supports `Result.retry()` if killed/offline, and builds the exact worker needed for Phase 2 daily background sync.

3. **Should we add a retry mechanism after all operators finish?**
   - **Yes — a targeted Pass 2 retry, not a full re-run.**
   - Currently, `CtbSyncFetcher` and `NlbSyncFetcher` already run 3 per-operator cool-down passes (`3s → 6s → 9s`), **but**:
     - Because `CTB` and `NLB` run concurrently on the shared host `rt.data.gov.hk`, one operator's retries can still collide with the other's main traffic.
     - `KMB` has no post-pass retry (only per-request linear backoff `15s → 30s → 45s → 60s`).
     - If any call fails after Pass 1, the user's only option is restarting all operators from scratch (~2,500–3,000 calls for CTB alone).
   - Adding a **targeted Pass 2** after *all* operators finish Pass 1 (once shared hosts are completely quiet) retries **only the failed datasets / failed route-stop keys / failed stop IDs** sequentially at low concurrency (1–2), and reuses the single `syncStartAt` timestamp so Room can safely finish stale pruning and mark `SUCCESS` if everything recovers.

4. **What other improvements were discovered in the current code?**
   - **Bug/bottleneck in `RateLimitedExecutor`:** Currently, when a request hits HTTP `403`/`429`/`5xx` or `IOException`, it **holds both `bucketGate` and `hostGate` permits while sleeping inside `delay(waitMs)`**. Under slow networks or throttling, sleeping requests block all other requests on `rt.data.gov.hk` instead of coordinating a shared cooldown.
   - **No connectivity check before/between passes:** If the phone loses internet briefly, retries burn through attempts instead of waiting for connectivity or handing off to `WorkManager` `Result.retry()`.
   - **No stale `SYNCING` recovery on startup:** If the OS kills the process mid-sync, `transit_sync_state` remains `"SYNCING"` in SQLite until the next sync.
   - **Noisy single-string `progressLabel`:** Concurrent operators overwrite the same string, making it hard to tell which operator is actually progressing vs stuck.

---

## Architecture Overview

```mermaid
flowchart TD
    UI["TransitScreen\n(Manual Refresh)"] --> MGR["TransitSyncManager\n(Coordinator + UI State)"]
    MGR --> SCH["WorkManager\n(Unique One-Time Work,\nNetworkType.CONNECTED)"]
    SCH --> WK["TransitSyncWorker\n(@HiltWorker, Foreground dataSync\nNotification)"]
    WK --> MGR

    MGR --> REC["Startup / Pre-Run Check:\nRecover stale SYNCING rows"]
    REC --> P1["Pass 1: Enabled Operators\nin Parallel\n(KMB / CTB / NLB)"]
    P1 --> EXEC["Improved RateLimitedExecutor\n• Release gate during delay()\n• Shared host cooldownUntilMs\n  on 403/429/Retry-After"]
    EXEC --> DB1["Per-Operator Atomic WAL Commit\n• Full success: upsert + prune + SUCCESS\n• Partial failure: upsert only + keep\n  old rows + FAILED + PendingRetry"]

    DB1 --> CHECK{"Any operator\nhas retryable\nfailures?"}
    CHECK -- No --> DONE["Update UI & Notification:\nSync Complete (SUCCESS)"]
    CHECK -- Yes --> NET{"Network\nConnected?"}
    NET -- No --> WRETRY["Return Result.retry()\n(WorkManager resumes when online)"]
    NET -- Yes --> COOL["Cool-down Wait\n(e.g. 20s, hosts are quiet)"]
    COOL --> P2["Pass 2: Targeted Retry\n(Sequential, Concurrency 1–2,\nFailed Keys/Datasets ONLY)"]
    P2 --> DB2["Atomic WAL Commit:\nRecovered rows stamped with\nsame syncStartAt → prune if 0 left"]
    DB2 --> DONE2["Update UI & Notification:\nSuccess or Remaining Failed Summary"]
```

---

## User Review Required

> [!IMPORTANT]
> **Centralized File Ownership (`AGENTS.md`)**
> Implementing this plan touches both **Master-owned** and **`transit`-owned** files:
> - **Master-owned:** `app/src/main/AndroidManifest.xml` (foreground service permissions & `SystemForegroundService` `dataSync` declaration).
> - **`transit`-owned:** `feature/transit/data/sync/**`, `feature/transit/data/local/dao/TransitSyncStateDao.kt`, `feature/transit/ui/TransitViewModel.kt`, `feature/transit/ui/TransitScreen.kt`, and unit tests under `app/src/test/.../feature/transit/**`.
>
> All existing dependencies (`work-runtime-ktx`, `hilt-work`, `room`, `okhttp`) are already present in `app/build.gradle.kts` — **no Gradle dependency changes needed**.

> [!WARNING]
> **Android 13+ Notification Permission (`POST_NOTIFICATIONS`)**
> For a `dataSync` Foreground Service on Android 13+, the system only displays the live progress notification if `POST_NOTIFICATIONS` is granted. WorkManager will still execute the foreground work even if denied, or we can request the permission cleanly when the user taps **重新整理** for the first time.

---

## Open Questions

> [!NOTE]
> **Confirmed Decisions:**
> 1. **Blank screen body:** Keep `TransitScreen` body blank with **no** "Retry Failed Only" button — refresh should finish successfully on its own automatically.
> 2. **Automatic Pass 2 retry:** Approved — wait **20 seconds** after all operators finish Pass 1, then automatically run **1 sequential targeted retry pass** for only the failed items/datasets (concurrency `1–2`, skipping permanent errors like `400`/`404`).
>
> 3. **Offline / OS-killed recovery (Option A):** Approved — `TransitSyncWorker` returns `Result.retry()` (up to 2 extra automatic attempts with exponential backoff) when the phone loses internet or Android closes the app mid-refresh.

---

## Proposed Changes

### Component 1: Foreground Service Manifest Wiring *(Master-Owned)*

#### [MODIFY] [AndroidManifest.xml](file:///d:/HO/Favour/Learning/Vibe_Coding/Antigravity/MyApp/app/src/main/AndroidManifest.xml)
- Add permissions required for foreground `dataSync` WorkManager execution (required for `targetSdk = 34`, future-proof for `compileSdk = 35`):
  - `android.permission.FOREGROUND_SERVICE`
  - `android.permission.FOREGROUND_SERVICE_DATA_SYNC`
  - `android.permission.POST_NOTIFICATIONS`
- Declare WorkManager's `SystemForegroundService` with `android:foregroundServiceType="dataSync"`:
```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />

<!-- Inside <application> -->
<service
    android:name="androidx.work.impl.foreground.SystemForegroundService"
    android:foregroundServiceType="dataSync"
    tools:node="merge" />
```
- Update `AGENTS.md` inventory if any new Master-owned files are added (none expected here).

---

### Component 2: Host-Aware `RateLimitedExecutor` *(Transit-Owned)*

#### [MODIFY] [RateLimitedExecutor.kt](file:///d:/HO/Favour/Learning/Vibe_Coding/Antigravity/MyApp/app/src/main/java/com/example/lifeapp/feature/transit/data/sync/util/RateLimitedExecutor.kt)
Fix the permit-holding-during-backoff bottleneck while **strictly respecting** server rate limits:
1. Add per-host shared cooldown tracking (`hostCooldownUntilMs = ConcurrentHashMap<String, AtomicLong>()`).
2. Add a small helper `awaitHostCooldown(host)` that sleeps *outside* both `bucketGate` and `hostGate` whenever a host is in a cooldown window.
3. Move the retry `delay(waitMs)` **outside** the `bucketGate`/`hostGate` acquisition block:
   - Acquire `bucketGate` → `hostGate`.
   - Execute `block()`.
   - Release `hostGate` → `bucketGate` in `finally`.
   - If retryable:
     - For rate-limit codes (`403`, `429`) or `Retry-After` responses, extend `hostCooldownUntilMs[host]` using `accumulateAndGet(now + waitMs, ::maxOf)`.
     - Call `onRetry?.invoke(attempt, statusCode, waitMs)`.
     - Call `delay(waitMs)` **with no gate held**, then loop to re-acquire and retry.
4. For non-retryable HTTP errors (e.g., `400`, `404`), return immediately without delay.

```kotlin
// Pseudocode inside execute(...) loop:
while (true) {
    attempt++
    awaitHostCooldown(host)

    var retryWaitMs: Long? = null
    var retryStatusCode = 0
    var outcome: Response<T>? = null
    var thrownIo: IOException? = null

    bucketGate.acquire()
    try {
        hostGate.acquire()
        try {
            val response = block()
            val code = response.code()
            if (code in retryStatusCodes && attempt < maxAttempts) {
                retryStatusCode = code
                retryWaitMs = computeWaitMs(response, attempt, baseDelayMs, maxDelayMs, linearBackoff)
                if (code == 403 || code == 429 || response.headers()["Retry-After"] != null) {
                    recordHostCooldown(host, retryWaitMs)
                }
            } else {
                outcome = response
            }
        } catch (e: IOException) {
            if (attempt >= maxAttempts) throw e
            thrownIo = e
            retryStatusCode = -1
            retryWaitMs = computeIoWaitMs(attempt, baseDelayMs, maxDelayMs, linearBackoff)
        } finally {
            hostGate.release()
        }
    } finally {
        bucketGate.release()
    }

    if (outcome != null) return outcome
    val waitMs = retryWaitMs ?: throw (thrownIo ?: IllegalStateException("Missing retry state"))
    onRetry?.invoke(attempt, retryStatusCode, waitMs)
    delay(waitMs)
}
```
> [!TIP]
> Releasing permits while sleeping means:
> - On `rt.data.gov.hk`, a single timed-out request no longer stalls all 5 other slots.
> - On `429` / `403`, `recordHostCooldown(...)` automatically pauses **both** CTB and NLB briefly together so neither keeps hammering a throttled host.
> - On KMB (`maxConcurrency = 1`), single-flight behavior is completely preserved.

---

### Component 3: WorkManager Background Execution & Foreground Notification *(Transit-Owned)*

#### [NEW] `TransitSyncWorker.kt`
Location: `feature/transit/data/sync/TransitSyncWorker.kt`
- `@HiltWorker` `CoroutineWorker` injecting `TransitSyncManager`.
- Input data keys:
  - `KEY_SYNC_MODE` (`FULL_REFRESH` | `ONGOING_SYNC`)
- Calls `setForeground(createForegroundInfo("準備同步交通資料..."))` (creates notification channel `transit_sync_channel` with `NotificationManager.IMPORTANCE_LOW`, ongoing progress notification with `ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC` on API 29+).
- Passes a lightweight progress callback so the notification text stays updated in real time (throttled to e.g. at most once per 1 second to avoid notification rate-limiting).
- Result mapping:
  - If all operators succeeded → `Result.success()`.
  - If sync was aborted due to lost connectivity or transient OS interruption and `runAttemptCount < MAX_WORKER_RETRIES` → `Result.retry()`.
  - Otherwise (partial failures after Pass 2, or max attempts reached) → `Result.failure()` (data that succeeded stays safely saved in Room; `transit_sync_state` records exact errors).

#### [NEW] `TransitSyncScheduler.kt`
Location: `feature/transit/data/sync/TransitSyncScheduler.kt`
- `@Singleton` helper wrapping `WorkManager.getInstance(context)`:
  - `enqueueManualSync(mode: SyncMode = SyncMode.FULL_REFRESH)` using:
    - `OneTimeWorkRequestBuilder<TransitSyncWorker>()`
    - `Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()`
    - `OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST` (`setExpedited(...)` where supported)
    - `ExistingWorkPolicy.KEEP` with unique name `"TransitSyncWorker_Manual"` (prevents duplicate overlapping syncs)
    - Exponential backoff policy (`30s`) for `Result.retry()`
  - `observeActiveSyncInfo(): Flow<List<WorkInfo>>` so UI can stay synchronized even if the app process was recreated while WorkManager was running.

#### [NEW] `TransitConnectivityChecker.kt`
Location: `feature/transit/data/sync/util/TransitConnectivityChecker.kt`
- Uses `ConnectivityManager` + `NetworkCapabilities.NET_CAPABILITY_INTERNET` (and `NET_CAPABILITY_VALIDATED` when available) to check connectivity before starting Pass 1 and before starting Pass 2.
- Injectable so unit tests can stub online/offline states deterministically.

---

### Component 4: Targeted Pass 2 Retry & Stale `SYNCING` Recovery *(Transit-Owned)*

#### [MODIFY] [TransitSyncStateDao.kt](file:///d:/HO/Favour/Learning/Vibe_Coding/Antigravity/MyApp/app/src/main/java/com/example/lifeapp/feature/transit/data/local/dao/TransitSyncStateDao.kt)
Add a query to recover rows orphaned by a process kill:
```kotlin
@Query(
    """
    UPDATE transit_sync_state
    SET status = 'FAILED',
        last_error = COALESCE(last_error, :reason)
    WHERE status = 'SYNCING'
    """
)
suspend fun markStaleSyncingAsFailed(reason: String): Int
```

#### [MODIFY] [TransitSyncModels.kt](file:///d:/HO/Favour/Learning/Vibe_Coding/Antigravity/MyApp/app/src/main/java/com/example/lifeapp/feature/transit/data/sync/TransitSyncModels.kt)
Extend models cleanly (keeping backward compatibility for tests):
- `PendingRetryPlan` sealed interface (typed per operator, carrying *only* the failed keys + context needed to finalize stale pruning using the same `syncStartAt`):
  - `KmbRetryPlan(failedDatasets: Set<String>, syncStartAt: Long, ...)`
  - `CtbRetryPlan(failedRouteStopKeys: Set<String>, failedStopIds: Set<String>, masterRoutesByNo: Map<String, ...>, ...)`
  - `NlbRetryPlan(failedRouteIds: Set<String>, routesById: Map<String, ...>, ...)`
- Add optional `val retryPlan: PendingRetryPlan? = null` and `val hasRetryableFailures: Boolean = false` to `OperatorSyncResult`.
- Add `val operatorStatuses: Map<String, String> = emptyMap()` to `TransitSyncUiState` so UI progress doesn't overwrite itself blindly.

#### [MODIFY] [OperatorSyncFetcher.kt](file:///d:/HO/Favour/Learning/Vibe_Coding/Antigravity/MyApp/app/src/main/java/com/example/lifeapp/feature/transit/data/sync/fetcher/OperatorSyncFetcher.kt)
Add a default-implemented `retryPending` method so existing/future fetchers remain easy to implement:
```kotlin
interface OperatorSyncFetcher {
    val operatorCode: String

    suspend fun sync(
        mode: SyncMode,
        syncStartAt: Long,
        onProgress: (String) -> Unit
    ): OperatorSyncResult

    /**
     * Targeted second-pass retry executed sequentially after all operators finish Pass 1.
     * Reuses the original [syncStartAt] so a full recovery can safely complete stale pruning.
     */
    suspend fun retryPending(
        plan: PendingRetryPlan,
        mode: SyncMode,
        onProgress: (String) -> Unit
    ): OperatorSyncResult? = null
}
```

#### [MODIFY] [KmbSyncFetcher.kt](file:///d:/HO/Favour/Learning/Vibe_Coding/Antigravity/MyApp/app/src/main/java/com/example/lifeapp/feature/transit/data/sync/fetcher/KmbSyncFetcher.kt)
- Record which dataset(s) among `ROUTES`, `STOPS`, `ROUTE_STOPS` failed with a **retryable** error (403/429/5xx/IOException/empty timeout).
- Return `KmbRetryPlan` when at least one dataset failed due to a retryable error.
- Implement `retryPending(...)` to re-fetch **only** the failed dataset(s) with `maxConcurrency = 1`, commit atomically with the original `syncStartAt`, and mark `SUCCESS` if all recovered.

#### [MODIFY] [CtbSyncFetcher.kt](file:///d:/HO/Favour/Learning/Vibe_Coding/Antigravity/MyApp/app/src/main/java/com/example/lifeapp/feature/transit/data/sync/fetcher/CtbSyncFetcher.kt)
- If the initial `getRoutes()` call fails with a retryable error, return `CtbRetryPlan(fullRetry = true, ...)`.
- If only a subset of `route-stop` or `stop` calls fail after Pass 1 + its internal cool-downs, still upsert all succeeded rows stamped with `syncStartAt` (no stale prune) and return `CtbRetryPlan` holding the remaining failed keys.
- Implement `retryPending(...)` to:
  1. Re-fetch **only** `failedRouteStopKeys` with `limiterKey = "CTB:finalRetry"`, `maxConcurrency = 1` (or `2`), `maxAttempts = 3`.
  2. Discover any new `stopId`s from recovered route-stops and add them to `failedStopIds`.
  3. Re-fetch **only** `failedStopIds` with `maxConcurrency = 1` (or `2`), `maxAttempts = 3`.
  4. Commit recovered rows inside `database.withTransaction` stamped with the original `syncStartAt`. If `remainingRouteStopFailures == 0 && remainingStopFailures == 0`, run the guarded stale prune (`WHERE synced_at < syncStartAt`, 50% threshold) and mark `SUCCESS`. Otherwise update `transit_sync_state.last_error` with the reduced failure count.

#### [MODIFY] [NlbSyncFetcher.kt](file:///d:/HO/Favour/Learning/Vibe_Coding/Antigravity/MyApp/app/src/main/java/com/example/lifeapp/feature/transit/data/sync/fetcher/NlbSyncFetcher.kt)
- Same pattern as CTB:
  - Full retry plan if `getRoutes()` failed with a retryable error.
  - Otherwise partial `NlbRetryPlan(failedRouteIds = ...)` with original `syncStartAt`.
  - `retryPending(...)` re-fetches **only** `failedRouteIds` at concurrency `1`–`2`, upserts recovered rows with original `syncStartAt`, and finishes guarded stale prune + `SUCCESS` when 0 failures remain.

#### [MODIFY] [TransitSyncManager.kt](file:///d:/HO/Favour/Learning/Vibe_Coding/Antigravity/MyApp/app/src/main/java/com/example/lifeapp/feature/transit/data/sync/TransitSyncManager.kt)
1. On `init`, run `syncStateDao.markStaleSyncingAsFailed("上次同步未完成（應用程式可能曾被系統中止）")` only if no active sync worker is running.
2. `startFullRefresh()` delegates to `TransitSyncScheduler.enqueueManualSync(SyncMode.FULL_REFRESH)` instead of running in a raw unguarded coroutine.
3. Inside `runSync(mode, onNotificationProgress)`:
   - Track per-operator progress in a map so status reads compactly (e.g., `KMB:✓ CTB:序120/650 NLB:✓`) rather than letting operators clobber each other.
   - Check connectivity before Pass 1; if offline, return a distinct `SyncRunOutcome.RetryableOffline` so `TransitSyncWorker` returns `Result.retry()`.
   - Run **Pass 1** concurrently across enabled operators (unchanged atomic WAL guarantees).
   - Collect all operators with `retryPlan != null && hasRetryableFailures`.
   - If non-empty:
     - Check connectivity again; if offline, skip Pass 2 and surface `RetryableOffline` (while keeping Pass 1's valid rows saved!).
     - Update progress to `冷卻重試中 20s (N 家)` and `delay(FINAL_RETRY_COOLDOWN_MS)`.
     - Run **Pass 2 sequentially** (one operator at a time) calling `fetcher.retryPending(plan, mode, ...)`.
     - Replace each operator's Pass 1 result with its Pass 2 result.
   - Compute final summary message, update `lastSuccessAt`, `isSyncing = false`, and return a structured `SyncRunOutcome`.

---

### Component 5: ViewModel & Minimal UI Integration *(Transit-Owned)*

#### [MODIFY] [TransitViewModel.kt](file:///d:/HO/Favour/Learning/Vibe_Coding/Antigravity/MyApp/app/src/main/java/com/example/lifeapp/feature/transit/ui/TransitViewModel.kt)
- Expose `syncState: StateFlow<TransitSyncUiState>`.
- Observe `TransitSyncScheduler.observeActiveSyncInfo()` so UI immediately reflects active background sync state after app restart / process recreation.

#### [MODIFY] [TransitScreen.kt](file:///d:/HO/Favour/Learning/Vibe_Coding/Antigravity/MyApp/app/src/main/java/com/example/lifeapp/feature/transit/ui/TransitScreen.kt)
- Keep top bar + bottom bar wired to `syncState` (`trailingInfo` shows compact per-operator progress while syncing, and `更新: yyyyMMdd HH:mm:ss` when idle).
- Body remains **blank** (no extra retry button — refresh resolves failed items automatically via Pass 2).
- Completion `Toast` clearly distinguishes:
  - All succeeded (`同步完成：成功 3/3`)
  - Recovered via Pass 2 (`同步完成：成功 3/3（含最終重試恢復）`)
  - Partial/failed (`同步完成：成功 2/3，失敗 1（...）`).

---

## Verification Plan

### Automated Tests
Run from `d:\HO\Favour\Learning\Vibe_Coding\Antigravity\MyApp`:
```powershell
.\gradlew.bat testDebugUnitTest
.\gradlew.bat assembleDebug
```
Planned new/updated unit tests under `app/src/test/java/com/example/lifeapp/feature/transit/`:
1. **`RateLimitedExecutorTest.kt` (extend):**
   - Verify a sleeping retry does **not** hold concurrency permits for unrelated requests (e.g., `IOException` retry on request A lets request B proceed immediately).
   - Verify HTTP `429` / `Retry-After` triggers shared `hostCooldownUntilMs` so another caller on the same host waits before firing.
   - Verify non-retryable HTTP `404` returns immediately without retrying.
2. **`TransitSyncManagerRetryTest.kt` (new):**
   - Verify Pass 2 runs **only after all operators finish Pass 1**, sequentially, and **only** calls `retryPending` on operators with retryable failures.
   - Verify non-retryable failures skip Pass 2.
   - Verify Pass 2 recovery changes final state to `SUCCESS` and clears pending errors.
   - Verify offline connectivity check returns `RetryableOffline` before burning retries.
   - Verify stale `SYNCING` rows are recovered to `FAILED` on init when no worker is active.
3. **Existing fetcher/parser tests:** Confirm `CtbJsonParsingTest`, `KmbJsonParsingTest`, `NlbJsonParsingTest`, `TransitSyncConfigTest`, `CsvParserTest`, and `TransitKeyUtilsTest` remain green.

### Manual Verification (On Physical Device / Emulator)
1. **Background app-switch test:**
   - Open Transit sub-app → tap **重新整理**.
   - Confirm notification appears (`交通資料同步中…`) with live progress.
   - Immediately switch to another app (e.g., Chrome/Settings) and lock screen for 30–60 seconds.
   - Observe the notification continues advancing while LifeApp is backgrounded.
   - Switch back to LifeApp → UI immediately reflects current progress (or completed result) without stalling.
2. **Slow / interrupted network test:**
   - Throttle network or toggle Airplane Mode briefly mid-sync.
   - Confirm `WorkManager` pauses/retries cleanly rather than crashing or hanging, and old Room rows remain intact throughout.
   - Re-enable network → confirm Pass 2 / WorkManager recovers failed items.
3. **Room DB export inspection:**
   - Return to `HubScreen` → tap **匯出 Room DB 到 Android/data/**.
   - Open `lifeapp_database_export.db` in DB Browser for SQLite and confirm:
     - `transit_sync_state` shows `SUCCESS` for `KMB`, `CTB`, `NLB` (no rows stuck in `SYNCING`).
     - Row counts match full expected datasets with no duplicates and no missing routes/stops after Pass 2 recovery.
4. **Forced-kill recovery test:**
   - Start a sync, force-stop the app mid-sync, reopen LifeApp → verify stale `SYNCING` rows are cleaned up to `FAILED` rather than remaining permanently stuck.
