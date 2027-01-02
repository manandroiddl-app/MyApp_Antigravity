package com.example.lifeapp.feature.transit.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import com.example.lifeapp.feature.transit.data.local.dao.TransitBookmarkDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitOperatorDao
import com.example.lifeapp.feature.transit.data.local.dao.TransitRouteDao
import com.example.lifeapp.feature.transit.data.local.entity.TransitOperatorEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteEntity
import com.example.lifeapp.feature.transit.data.local.model.BookmarkWithDetails
import com.example.lifeapp.feature.transit.data.sync.TransitSyncManager
import com.example.lifeapp.feature.transit.data.sync.TransitSyncScheduler
import com.example.lifeapp.feature.transit.data.sync.TransitSyncUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class TransitTab(val label: String) {
    SEARCH_ROUTE("搜尋路線"),
    BOOKMARK_ETA("車站ETA")
}

data class TransitUiState(
    val currentTab: TransitTab = TransitTab.SEARCH_ROUTE,
    val searchQuery: String = "",
    val searchMode: RouteSearchMode = RouteSearchMode.WILDCARD,
    val selectedOperatorCodes: Set<String> = emptySet(),
    val availableOperatorCodes: Set<String> = emptySet(),
    val operators: List<TransitOperatorEntity> = emptyList(),
    val operatorsByCode: Map<String, TransitOperatorEntity> = emptyMap(),
    val isLoadingRoutes: Boolean = true,
    val hasAnyRoutesInDb: Boolean = false,
    val filteredRoutes: List<TransitRouteEntity> = emptyList(),
    val digitKeys: List<Char> = emptyList(),
    val letterKeys: List<Char> = emptyList(),
    val otherKeys: List<Char> = emptyList(),
    val bookmarks: List<BookmarkWithDetails> = emptyList()
)

private data class ComputedSearchState(
    val searchQuery: String,
    val searchMode: RouteSearchMode,
    val selectedOperatorCodes: Set<String>,
    val operators: List<TransitOperatorEntity>,
    val operatorsByCode: Map<String, TransitOperatorEntity>,
    val hasAnyRoutesInDb: Boolean,
    val result: RouteSearchResult
)

@HiltViewModel
class TransitViewModel @Inject constructor(
    private val syncManager: TransitSyncManager,
    private val syncScheduler: TransitSyncScheduler,
    routeDao: TransitRouteDao,
    operatorDao: TransitOperatorDao,
    bookmarkDao: TransitBookmarkDao
) : ViewModel() {

    val syncState: StateFlow<TransitSyncUiState> = syncManager.uiState

    private val currentTab = MutableStateFlow(TransitTab.SEARCH_ROUTE)
    private val searchQuery = MutableStateFlow("")
    private val searchMode = MutableStateFlow(RouteSearchMode.WILDCARD)
    private val selectedOperatorCodes = MutableStateFlow<Set<String>>(emptySet())

    private val computedSearchFlow = combine(
        routeDao.observeAll(),
        operatorDao.observeAll(),
        selectedOperatorCodes,
        searchQuery,
        searchMode
    ) { allRoutes, operators, operatorCodes, query, mode ->
        val operatorsByCode = operators.associateBy { it.operatorCode }
        val result = TransitRouteFilter.filter(
            allRoutes = allRoutes,
            operatorsByCode = operatorsByCode,
            selectedOperatorCodes = operatorCodes,
            rawQuery = query,
            mode = mode
        )
        ComputedSearchState(
            searchQuery = query,
            searchMode = mode,
            selectedOperatorCodes = operatorCodes,
            operators = operators,
            operatorsByCode = operatorsByCode,
            hasAnyRoutesInDb = allRoutes.isNotEmpty(),
            result = result
        )
    }.flowOn(Dispatchers.Default)

    val uiState: StateFlow<TransitUiState> = combine(
        currentTab,
        computedSearchFlow,
        bookmarkDao.observeAllWithDetails()
    ) { tab, computed, bookmarks ->
        TransitUiState(
            currentTab = tab,
            searchQuery = computed.searchQuery,
            searchMode = computed.searchMode,
            selectedOperatorCodes = computed.selectedOperatorCodes,
            availableOperatorCodes = computed.result.availableOperatorCodes,
            operators = computed.operators,
            operatorsByCode = computed.operatorsByCode,
            isLoadingRoutes = false,
            hasAnyRoutesInDb = computed.hasAnyRoutesInDb,
            filteredRoutes = computed.result.filteredRoutes,
            digitKeys = computed.result.digitKeys,
            letterKeys = computed.result.letterKeys,
            otherKeys = computed.result.otherKeys,
            bookmarks = bookmarks
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = TransitUiState()
    )

    init {
        viewModelScope.launch {
            syncScheduler.observeManualSyncWorkInfo().collect { infos ->
                val active = infos.any {
                    it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED
                }
                if (!active) {
                    syncManager.onWorkStateInactiveIfIdle()
                }
            }
        }
    }

    fun selectTab(tab: TransitTab) {
        currentTab.value = tab
    }

    fun onKeypadCharClick(char: Char) {
        searchQuery.update { it + char.uppercaseChar() }
    }

    fun onFullSearchQueryChange(query: String) {
        searchQuery.value = query
    }

    fun onBackspaceClick() {
        searchQuery.update { current ->
            if (current.isEmpty()) current else current.dropLast(1)
        }
    }

    fun onClearQueryClick() {
        searchQuery.value = ""
    }

    fun setSearchMode(mode: RouteSearchMode) {
        val previous = searchMode.value
        searchMode.value = mode
        if (!previous.usesFloatingKeypad && mode.usesFloatingKeypad) {
            searchQuery.update { it.trim().uppercase() }
        }
    }

    fun toggleOperator(operatorCode: String) {
        selectedOperatorCodes.update { current ->
            if (operatorCode in current) current - operatorCode else current + operatorCode
        }
    }

    fun clearOperators() {
        selectedOperatorCodes.value = emptySet()
    }

    fun triggerFullRefresh() {
        syncManager.startFullRefresh()
    }

    fun clearCompletionMessage() {
        syncManager.clearCompletionMessage()
    }
}
