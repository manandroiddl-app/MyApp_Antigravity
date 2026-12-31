package com.example.lifeapp.feature.transit.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.lifeapp.core.theme.BackgroundLight
import com.example.lifeapp.core.ui.StandardScreenUiConfig
import com.example.lifeapp.core.util.DateTimeUtils

@Composable
fun TransitScreen(
    viewModel: TransitViewModel,
    onUiConfigChange: (StandardScreenUiConfig) -> Unit
) {
    val syncState by viewModel.syncState.collectAsStateWithLifecycle()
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

    val lastSuccessAt = syncState.lastSuccessAt
    val trailingInfo = when {
        syncState.isSyncing -> syncState.progressLabel ?: "同步中..."
        lastSuccessAt != null -> DateTimeUtils.formatRefreshLabel(
            DateTimeUtils.formatEpochMillis(lastSuccessAt)
        )
        else -> null
    }

    LaunchedEffect(trailingInfo, syncState.isSyncing) {
        onUiConfigChange(
            StandardScreenUiConfig(
                title = "交通工具到站資訊",
                trailingInfo = trailingInfo,
                isRefreshing = syncState.isSyncing,
                onRefresh = onRefreshClick
            )
        )
    }

    LaunchedEffect(syncState.completionMessage) {
        syncState.completionMessage?.let { message ->
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            viewModel.clearCompletionMessage()
        }
    }

    // Prototype scope: body content is intentionally blank while verifying Room DB loading.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BackgroundLight)
    )
}
