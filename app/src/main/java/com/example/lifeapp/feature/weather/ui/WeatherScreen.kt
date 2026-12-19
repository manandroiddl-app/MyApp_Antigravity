package com.example.lifeapp.feature.weather.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.lifeapp.core.theme.PrimaryDarkBlue
import com.example.lifeapp.core.theme.PrimaryLightBlue
import com.example.lifeapp.core.theme.TextDark
import com.example.lifeapp.core.theme.TextGray
import com.example.lifeapp.core.theme.WarningRed
import com.example.lifeapp.core.ui.AutoRefreshLifecycleHandler
import com.example.lifeapp.core.ui.FullPageLoading
import com.example.lifeapp.core.ui.StandardScreenUiConfig
import com.example.lifeapp.core.util.DateTimeUtils
import com.example.lifeapp.feature.weather.data.model.DistrictRainfall
import com.example.lifeapp.feature.weather.data.model.DistrictTemperature

private val WeatherAmberAccent = Color(0xFFE65100)
private val WeatherAmberSurface = Color(0xFFFFF3E0)
private val WeatherAmberBadge = Color(0xFFFFE0B2)
private val WeatherSubtleSurface = Color(0xFFF8FAFC)
private val WeatherMutedSurface = Color(0xFFF5F5F5)
private val WeatherBlueDivider = Color(0xFFB3E5FC)
private val WeatherNeutralDivider = Color(0xFFEEEEEE)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WeatherScreen(
    viewModel: WeatherViewModel,
    onUiConfigChange: (StandardScreenUiConfig) -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var selectedWarningCode by rememberSaveable { mutableStateOf<String?>(null) }
    var showRainfallSheet by rememberSaveable { mutableStateOf(false) }
    var showTempSheet by rememberSaveable { mutableStateOf(false) }

    val activeWarnings = remember(uiState.warningSummary) {
        uiState.warningSummary.filter { it.code != "CANCEL" }
    }
    val selectedWarning = selectedWarningCode?.let { code ->
        activeWarnings.firstOrNull { it.code == code }
    }

    LaunchedEffect(selectedWarningCode, selectedWarning) {
        if (selectedWarningCode != null && selectedWarning == null) {
            selectedWarningCode = null
        }
    }

    LaunchedEffect(uiState.updateTime, uiState.isRefreshing) {
        onUiConfigChange(
            StandardScreenUiConfig(
                title = "香港天氣",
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
    val isMissingData = !isInitialLoading && uiState.updateTime.isEmpty()

    when {
        isInitialLoading -> {
            FullPageLoading(color = PrimaryDarkBlue)
        }
        isMissingData -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "暫無可顯示的天氣資料，請點擊重新整理再試。",
                    color = WarningRed,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center
                )
            }
        }
        else -> {
            val keyedForecasts = remember(uiState.nineDayForecast) {
                buildUniqueKeyedItems(uiState.nineDayForecast) { it.forecastDate }
            }
            val displayHumidity = uiState.humidityValue
                ?: uiState.districtTemperatures.firstOrNull { it.humidityValue != null }?.humidityValue

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (activeWarnings.isNotEmpty()) {
                    item(key = "warnings_section") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(PrimaryLightBlue, shape = RoundedCornerShape(12.dp))
                                .padding(12.dp)
                        ) {
                            Text(
                                text = "⚠️ 生效中的天氣警告 (點擊查看詳情)",
                                fontWeight = FontWeight.Bold,
                                color = PrimaryDarkBlue,
                                fontSize = 15.sp
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            activeWarnings.forEach { warning ->
                                val isPre8 = warning.isTcPre8()
                                val cardBgColor = if (isPre8) WeatherAmberSurface else Color.White

                                Card(
                                    onClick = { selectedWarningCode = warning.code },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    colors = CardDefaults.cardColors(containerColor = cardBgColor)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        val iconUrl = warning.getIconUrl()
                                        val fallbackEmoji = if (warning.code == "SWT") "💡" else "🚨"
                                        if (iconUrl != null) {
                                            WeatherIconImage(
                                                imageUrl = iconUrl,
                                                contentDescription = warning.name,
                                                fallbackText = fallbackEmoji,
                                                modifier = Modifier.size(36.dp),
                                                fallbackFontSize = 18.sp
                                            )
                                            Spacer(modifier = Modifier.width(12.dp))
                                        } else {
                                            Text(
                                                text = "$fallbackEmoji ",
                                                fontSize = 18.sp
                                            )
                                        }

                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                val displayName = if (warning.code == "SWT" && warning.detailsList.size > 1) {
                                                    "${warning.name} (共 ${warning.detailsList.size} 條)"
                                                } else {
                                                    warning.name
                                                }

                                                Text(
                                                    text = displayName,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (isPre8) WeatherAmberAccent else PrimaryDarkBlue,
                                                    fontSize = 15.sp,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )

                                                if (isPre8) {
                                                    Spacer(modifier = Modifier.width(8.dp))
                                                    Surface(
                                                        color = WeatherAmberBadge,
                                                        shape = RoundedCornerShape(4.dp)
                                                    ) {
                                                        Text(
                                                            text = "8號預警",
                                                            color = WeatherAmberAccent,
                                                            fontSize = 11.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "observation_card") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = Color.White),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "📍 本港氣象觀察",
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp,
                                color = PrimaryDarkBlue
                            )

                            Spacer(modifier = Modifier.height(12.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = { showTempSheet = true },
                                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryLightBlue),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                                ) {
                                    Text(
                                        text = if (uiState.isApparentTempMode) "🌡️ 查看分區體感" else "🌡️ 查看分區氣溫",
                                        color = PrimaryDarkBlue,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Button(
                                    onClick = { showRainfallSheet = true },
                                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryLightBlue),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                                ) {
                                    Text(
                                        text = "🌧️ 查看分區雨量",
                                        color = PrimaryDarkBlue,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(WeatherSubtleSurface, shape = RoundedCornerShape(8.dp))
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text("💧 相對濕度", fontSize = 12.sp, color = TextGray)
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = if (displayHumidity != null) "$displayHumidity%" else "--",
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = PrimaryDarkBlue,
                                        textAlign = TextAlign.Center
                                    )
                                }

                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text("☀️ 紫外線指數", fontSize = 12.sp, color = TextGray)
                                    Spacer(modifier = Modifier.height(4.dp))
                                    val uvText = uiState.uvIndexInfo?.let { uv ->
                                        "${uv.value} (${uv.desc})"
                                    } ?: "無資料"
                                    Text(
                                        text = uvText,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = PrimaryDarkBlue,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "today_forecast_card") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = PrimaryLightBlue)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "📝 今日天氣預報與概況",
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp,
                                color = PrimaryDarkBlue
                            )

                            Spacer(modifier = Modifier.height(12.dp))

                            if (uiState.generalSituation.isNotBlank()) {
                                Text(text = "🌐 華南天氣概況", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = PrimaryDarkBlue)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(text = uiState.generalSituation, fontSize = 13.sp, lineHeight = 19.sp, color = TextDark)
                                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = WeatherBlueDivider)
                            }

                            if (uiState.todayForecast.isNotBlank()) {
                                Text(text = "🌤️ 本港地區天氣預報", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = PrimaryDarkBlue)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(text = uiState.todayForecast, fontSize = 13.sp, lineHeight = 19.sp, color = TextDark)
                            }

                            if (uiState.outlook.isNotBlank()) {
                                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = WeatherBlueDivider)
                                Text(text = "🔮 未來展望", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = PrimaryDarkBlue)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(text = uiState.outlook, fontSize = 13.sp, lineHeight = 19.sp, color = TextDark)
                            }

                            if (uiState.tcInfo.isNotBlank()) {
                                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = WeatherBlueDivider)
                                Text(text = "🌀 熱帶氣旋消息", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = WarningRed)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(text = uiState.tcInfo, fontSize = 13.sp, lineHeight = 19.sp, color = TextDark)
                            }

                            if (uiState.fireDangerWarning.isNotBlank()) {
                                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = WeatherBlueDivider)
                                Text(text = "🔥 火災危險警告描述", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = WeatherAmberAccent)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(text = uiState.fireDangerWarning, fontSize = 13.sp, lineHeight = 19.sp, color = TextDark)
                            }
                        }
                    }
                }

                if (keyedForecasts.isNotEmpty()) {
                    item(key = "nine_day_header") {
                        Text(
                            text = "📅 九天天氣預報",
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            color = PrimaryDarkBlue
                        )
                    }
                    items(
                        items = keyedForecasts,
                        key = { it.first }
                    ) { (_, forecast) ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 12.dp)
                                ) {
                                    val formattedDate = if (forecast.forecastDate.length == 8 && forecast.forecastDate.all { it.isDigit() }) {
                                        "${forecast.forecastDate.substring(4, 6)}月${forecast.forecastDate.substring(6, 8)}日"
                                    } else {
                                        forecast.forecastDate
                                    }

                                    Text(
                                        text = "$formattedDate (${forecast.week})",
                                        fontWeight = FontWeight.Bold,
                                        color = PrimaryDarkBlue,
                                        fontSize = 15.sp
                                    )

                                    Spacer(modifier = Modifier.height(4.dp))

                                    Text(
                                        text = forecast.forecastWeather,
                                        fontSize = 13.sp,
                                        lineHeight = 18.sp,
                                        color = TextDark
                                    )

                                    Spacer(modifier = Modifier.height(6.dp))

                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "🌡️ ${forecast.forecastMintemp.value}°C - ${forecast.forecastMaxtemp.value}°C",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = PrimaryDarkBlue
                                        )
                                        if (forecast.forecastRh.maxrh > 0) {
                                            Text(
                                                text = "💧 ${forecast.forecastRh.minrh}% - ${forecast.forecastRh.maxrh}%",
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = PrimaryDarkBlue
                                            )
                                        }
                                    }

                                    if (forecast.wind.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "🚩 ${forecast.wind}",
                                            fontSize = 12.sp,
                                            color = TextDark
                                        )
                                    }

                                    if (forecast.psr.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "🌧️ 降雨概率: ${forecast.psr}",
                                            fontSize = 12.sp,
                                            color = PrimaryDarkBlue,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }

                                if (forecast.iconCode > 0) {
                                    Box(
                                        modifier = Modifier
                                            .size(52.dp)
                                            .background(
                                                color = PrimaryDarkBlue,
                                                shape = RoundedCornerShape(10.dp)
                                            )
                                            .padding(6.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        WeatherIconImage(
                                            imageUrl = "https://www.hko.gov.hk/images/HKOWxIconOutline/pic${forecast.iconCode}.png",
                                            contentDescription = forecast.forecastWeather.ifBlank { "天氣圖示" },
                                            fallbackText = "🌤️",
                                            modifier = Modifier.fillMaxSize(),
                                            fallbackFontSize = 22.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    selectedWarning?.let { warning ->
        val scrollState = rememberScrollState()
        AlertDialog(
            onDismissRequest = { selectedWarningCode = null },
            title = {
                val titleText = if (warning.code == "SWT" && warning.detailsList.size > 1) {
                    "💡 特別天氣提示 (共 ${warning.detailsList.size} 條)"
                } else {
                    "⚠️ ${warning.name} 詳情"
                }
                Text(text = titleText, fontWeight = FontWeight.Bold, color = PrimaryDarkBlue)
            },
            text = {
                Box(
                    modifier = Modifier
                        .heightIn(max = 400.dp)
                        .verticalScroll(scrollState)
                ) {
                    if (warning.detailsList.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            warning.detailsList.forEachIndexed { index, tip ->
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = WeatherSubtleSurface),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        if (warning.detailsList.size > 1) {
                                            Text(
                                                text = "📌 提示 ${index + 1}",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 12.sp,
                                                color = PrimaryDarkBlue
                                            )
                                            Spacer(modifier = Modifier.height(4.dp))
                                        }
                                        Text(
                                            text = tip,
                                            fontSize = 13.sp,
                                            lineHeight = 19.sp,
                                            color = TextDark
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        Text(
                            text = warning.details,
                            fontSize = 14.sp,
                            lineHeight = 22.sp,
                            color = TextDark
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedWarningCode = null }) {
                    Text("確定", color = PrimaryDarkBlue)
                }
            }
        )
    }

    if (showRainfallSheet) {
        ModalBottomSheet(
            onDismissRequest = { showRainfallSheet = false },
            containerColor = Color.White
        ) {
            RainfallSheetContent(
                rainfallList = uiState.districtRainfall,
                onClose = { showRainfallSheet = false }
            )
        }
    }

    if (showTempSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTempSheet = false },
            containerColor = Color.White
        ) {
            TempSheetContent(
                tempList = uiState.districtTemperatures,
                isApparentTempMode = uiState.isApparentTempMode,
                onToggleMode = { viewModel.toggleTemperatureMode() },
                onClose = { showTempSheet = false }
            )
        }
    }
}

@Composable
private fun WeatherIconImage(
    imageUrl: String,
    contentDescription: String,
    fallbackText: String,
    modifier: Modifier = Modifier,
    fallbackFontSize: TextUnit = 18.sp
) {
    var hasError by remember(imageUrl) { mutableStateOf(false) }
    if (hasError) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Text(text = fallbackText, fontSize = fallbackFontSize)
        }
    } else {
        AsyncImage(
            model = imageUrl,
            contentDescription = contentDescription,
            modifier = modifier,
            onError = { hasError = true }
        )
    }
}

@Composable
fun RainfallSheetContent(
    rainfallList: List<DistrictRainfall>,
    onClose: () -> Unit
) {
    val keyedRainfall = remember(rainfallList) {
        buildUniqueKeyedItems(rainfallList) { "${it.placeTc}_${it.placeEn}" }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "🌧️ 全港分區即時雨量",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = PrimaryDarkBlue,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onClose) {
                Text("關閉", color = TextGray)
            }
        }
        Text("過去一小時錄得之雨量 (毫米)", fontSize = 12.sp, color = TextGray)

        Spacer(modifier = Modifier.height(12.dp))

        if (keyedRainfall.isEmpty()) {
            Text("暫無分區雨量數據", color = TextGray, modifier = Modifier.padding(vertical = 20.dp))
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
            ) {
                items(
                    items = keyedRainfall,
                    key = { it.first }
                ) { (_, item) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${item.placeTc} (${item.placeEn})",
                            fontSize = 14.sp,
                            color = TextDark,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        )

                        val rainText = when {
                            item.max == 0 -> "0 mm"
                            item.min == item.max -> "${item.max} mm"
                            else -> "${item.min} - ${item.max} mm"
                        }
                        val badgeColor = if (item.max > 0) PrimaryLightBlue else WeatherMutedSurface
                        val textColor = if (item.max > 0) PrimaryDarkBlue else TextGray

                        Surface(
                            color = badgeColor,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = rainText,
                                color = textColor,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                    HorizontalDivider(color = WeatherNeutralDivider)
                }
            }
        }
        Spacer(modifier = Modifier.height(20.dp))
    }
}

@Composable
fun TempSheetContent(
    tempList: List<DistrictTemperature>,
    isApparentTempMode: Boolean,
    onToggleMode: () -> Unit,
    onClose: () -> Unit
) {
    val keyedTemps = remember(tempList) {
        buildUniqueKeyedItems(tempList) { "${it.placeTc}_${it.placeEn}" }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val titleText = if (isApparentTempMode) "🌡️ 全港分區體感溫度" else "🌡️ 全港分區即時氣溫"
            Text(
                text = titleText,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = PrimaryDarkBlue,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onClose) {
                Text("關閉", color = TextGray)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val subTitleText = if (isApparentTempMode) "結合分區風速與濕度計算之體感" else "即時錄得之區域氣溫"
            Text(
                text = subTitleText,
                fontSize = 12.sp,
                color = TextGray,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            )

            FilterChip(
                selected = isApparentTempMode,
                onClick = onToggleMode,
                label = {
                    Text(
                        text = if (isApparentTempMode) "顯示實測氣溫" else "切換體感溫度",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = WeatherAmberBadge,
                    selectedLabelColor = WeatherAmberAccent,
                    containerColor = PrimaryLightBlue,
                    labelColor = PrimaryDarkBlue
                )
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (keyedTemps.isEmpty()) {
            Text("暫無分區氣溫數據", color = TextGray, modifier = Modifier.padding(vertical = 20.dp))
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
            ) {
                items(
                    items = keyedTemps,
                    key = { it.first }
                ) { (_, item) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${item.placeTc} (${item.placeEn})",
                            fontSize = 14.sp,
                            color = TextDark,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        )

                        val displayText = if (isApparentTempMode && item.apparentTempValue != null) {
                            "${item.apparentTempValue}${item.unit}"
                        } else {
                            "${item.tempValue}${item.unit}"
                        }

                        val badgeBg = if (isApparentTempMode) WeatherAmberSurface else PrimaryLightBlue
                        val badgeText = if (isApparentTempMode) WeatherAmberAccent else PrimaryDarkBlue

                        Surface(
                            color = badgeBg,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = displayText,
                                color = badgeText,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                    HorizontalDivider(color = WeatherNeutralDivider)
                }
            }
        }
        Spacer(modifier = Modifier.height(20.dp))
    }
}

private fun <T> buildUniqueKeyedItems(
    items: List<T>,
    baseKeySelector: (T) -> String
): List<Pair<String, T>> {
    val seenCounts = mutableMapOf<String, Int>()
    return items.map { item ->
        val baseKey = baseKeySelector(item)
        val occurrence = seenCounts.getOrDefault(baseKey, 0)
        seenCounts[baseKey] = occurrence + 1
        val uniqueKey = if (occurrence == 0) baseKey else "${baseKey}_#$occurrence"
        uniqueKey to item
    }
}
