package com.example.lifeapp.feature.transit.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.lifeapp.core.theme.BackgroundLight
import com.example.lifeapp.core.theme.OutlineVariantLight
import com.example.lifeapp.core.theme.PrimaryDarkBlue
import com.example.lifeapp.core.theme.TextGray
import com.example.lifeapp.core.theme.WarningRed
import com.example.lifeapp.core.ui.StandardScreenUiConfig
import com.example.lifeapp.core.util.DateTimeUtils

internal const val MULTIPLE_FAILURES_LABEL = "多項資料更新失敗"

internal fun formatFailureTrailingInfo(failedOperators: List<String>): String {
    return when {
        failedOperators.size == 1 -> "${failedOperators.first()} 部份資料更新失敗"
        failedOperators.size == 2 -> "${failedOperators.joinToString("/")} 部份更新失敗"
        else -> MULTIPLE_FAILURES_LABEL
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransitScreen(
    viewModel: TransitViewModel,
    onUiConfigChange: (StandardScreenUiConfig) -> Unit
) {
    val syncState by viewModel.syncState.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Background sync proceeds regardless of notification permission outcome.
    }

    val onRefreshClick: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        viewModel.triggerFullRefresh()
    }

    val hasFailure = !syncState.isSyncing && syncState.failedOperators.isNotEmpty()
    val lastSuccessAt = syncState.lastSuccessAt
    val trailingInfo = when {
        syncState.isSyncing -> syncState.progressLabel ?: "同步中..."
        hasFailure -> formatFailureTrailingInfo(syncState.failedOperators)
        lastSuccessAt != null -> DateTimeUtils.formatRefreshLabel(
            DateTimeUtils.formatEpochMillis(lastSuccessAt)
        )
        else -> null
    }
    val trailingInfoColor = if (hasFailure) WarningRed else TextGray
    val trailingInfoOverflowFallback = if (hasFailure) MULTIPLE_FAILURES_LABEL else null

    LaunchedEffect(trailingInfo, trailingInfoColor, trailingInfoOverflowFallback, syncState.isSyncing) {
        onUiConfigChange(
            StandardScreenUiConfig(
                title = "交通工具到站資訊",
                trailingInfo = trailingInfo,
                isRefreshing = syncState.isSyncing,
                onRefresh = onRefreshClick,
                trailingInfoColor = trailingInfoColor,
                trailingInfoOverflowFallback = trailingInfoOverflowFallback
            )
        )
    }

    LaunchedEffect(syncState.completionMessage) {
        syncState.completionMessage?.let { message ->
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            viewModel.clearCompletionMessage()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BackgroundLight)
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            when (uiState.currentTab) {
                TransitTab.SEARCH_ROUTE -> RouteSearchTabContent(
                    uiState = uiState,
                    onKeypadCharClick = viewModel::onKeypadCharClick,
                    onFullSearchQueryChange = viewModel::onFullSearchQueryChange,
                    onBackspaceClick = viewModel::onBackspaceClick,
                    onClearQueryClick = viewModel::onClearQueryClick,
                    onSearchModeSelect = viewModel::setSearchMode,
                    onOperatorToggle = viewModel::toggleOperator,
                    onClearOperators = viewModel::clearOperators,
                    onRouteClick = { route ->
                        // Placeholder until Route Detail & Live ETA phase is implemented.
                        val operatorName = TransitUiStyle.resolveOperatorDisplayName(
                            operatorCode = route.operatorCode,
                            dbNameTc = uiState.operatorsByCode[route.operatorCode]?.nameTc
                        )
                        val label = TransitUiStyle.resolveRouteDisplayLabel(route, operatorName)
                        Toast.makeText(
                            context,
                            "$label（${route.origTc} → ${route.destTc}）— 車站詳情開發中",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                )
                TransitTab.BOOKMARK_ETA -> BookmarkEtaTabContent(
                    bookmarks = uiState.bookmarks,
                    operatorsByCode = uiState.operatorsByCode
                )
            }
        }

        HorizontalDivider(color = OutlineVariantLight)
        PrimaryTabRow(
            selectedTabIndex = uiState.currentTab.ordinal,
            containerColor = Color.White,
            contentColor = PrimaryDarkBlue,
            divider = {}
        ) {
            TransitTab.entries.forEach { tab ->
                val selected = uiState.currentTab == tab
                Tab(
                    selected = selected,
                    onClick = { viewModel.selectTab(tab) },
                    selectedContentColor = PrimaryDarkBlue,
                    unselectedContentColor = TextGray,
                    text = {
                        Text(
                            text = tab.label,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                )
            }
        }
    }
}
