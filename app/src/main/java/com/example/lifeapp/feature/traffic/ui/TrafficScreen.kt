package com.example.lifeapp.feature.traffic.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.lifeapp.core.theme.BackgroundLight
import com.example.lifeapp.core.theme.PrimaryDarkBlue
import com.example.lifeapp.core.theme.TextDark
import com.example.lifeapp.core.theme.TextGray
import com.example.lifeapp.core.theme.WarningRed
import com.example.lifeapp.core.ui.AutoRefreshLifecycleHandler
import com.example.lifeapp.core.ui.FullPageLoading
import com.example.lifeapp.core.ui.StandardScreenUiConfig
import com.example.lifeapp.core.util.DateTimeUtils

@Composable
fun TrafficScreen(
    viewModel: TrafficViewModel,
    onUiConfigChange: (StandardScreenUiConfig) -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(uiState.updateTime, uiState.isRefreshing) {
        onUiConfigChange(
            StandardScreenUiConfig(
                title = "特別交通消息",
                trailingInfo = uiState.updateTime
                    .takeIf { it.isNotBlank() }
                    ?.let(DateTimeUtils::formatRefreshLabel),
                isRefreshing = uiState.isRefreshing,
                onRefresh = { viewModel.refresh() }
            )
        )
    }

    LaunchedEffect(uiState.errorMessage) {
        uiState.errorMessage?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            viewModel.clearErrorMessage()
        }
    }

    AutoRefreshLifecycleHandler(
        onStartRefresh = { viewModel.startAutoRefresh() },
        onStopRefresh = { viewModel.stopAutoRefresh() },
        onResumeFetch = { viewModel.onResumeRefresh() }
    )

    val isInitialLoading = uiState.isLoading && uiState.updateTime.isEmpty()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BackgroundLight)
    ) {
        if (isInitialLoading) {
            FullPageLoading(color = PrimaryDarkBlue)
        } else if (uiState.trafficNews.isEmpty()) {
            val isMissingData = uiState.updateTime.isEmpty()
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isMissingData) {
                        "暫無可顯示的交通消息，請點擊重新整理再試。"
                    } else {
                        "目前全港交通大致暢順，沒有特別交通消息"
                    },
                    color = if (isMissingData) WarningRed else TextGray,
                    fontSize = 14.sp
                )
            }
        } else {
            val keyedNews = remember(uiState.trafficNews) {
                val seenCounts = mutableMapOf<String, Int>()
                uiState.trafficNews.map { item ->
                    val baseKey = item.msgId?.takeIf { it.isNotBlank() }
                        ?: "${item.referenceDate.orEmpty()}_${item.chinText.orEmpty().hashCode()}"
                    val occurrence = seenCounts.getOrDefault(baseKey, 0)
                    seenCounts[baseKey] = occurrence + 1
                    val uniqueKey = if (occurrence == 0) baseKey else "${baseKey}_#$occurrence"
                    uniqueKey to item
                }
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(16.dp)
            ) {
                items(
                    items = keyedNews,
                    key = { (key, _) -> key }
                ) { (_, item) ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = Color.White),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            item.referenceDate?.let { date ->
                                if (date.isNotBlank()) {
                                    Text(
                                        text = "⏱️ $date",
                                        fontSize = 12.sp,
                                        color = PrimaryDarkBlue,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                }
                            }
                            Text(
                                text = item.chinText ?: "",
                                fontSize = 14.sp,
                                lineHeight = 20.sp,
                                color = TextDark
                            )
                        }
                    }
                }
            }
        }
    }
}
