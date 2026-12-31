package com.example.lifeapp

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.lifeapp.config.repository.AppConfigRepository
import com.example.lifeapp.config.repository.ConfigLoadResult
import com.example.lifeapp.core.theme.BackgroundLight
import com.example.lifeapp.core.theme.LifeAppTheme
import com.example.lifeapp.core.theme.PrimaryDarkBlue
import com.example.lifeapp.core.theme.PrimaryLightBlue
import com.example.lifeapp.core.theme.TextDark
import com.example.lifeapp.core.theme.TextGray
import com.example.lifeapp.core.theme.WarningRed
import com.example.lifeapp.core.ui.StandardScreenScaffold
import com.example.lifeapp.core.ui.StandardScreenUiConfig
import com.example.lifeapp.core.util.DateTimeUtils
import com.example.lifeapp.feature.traffic.ui.TrafficScreen
import com.example.lifeapp.feature.traffic.ui.TrafficViewModel
import com.example.lifeapp.feature.transit.ui.TransitScreen
import com.example.lifeapp.feature.transit.ui.TransitViewModel
import com.example.lifeapp.feature.weather.ui.WeatherScreen
import com.example.lifeapp.feature.weather.ui.WeatherViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class Screen(val title: String, val isReady: Boolean) {
    HUB("生活大目錄", isReady = true),
    WEATHER("香港天氣", isReady = true),
    TRAFFIC("特別交通消息", isReady = true),
    BUS_SEARCH("交通工具到站資訊", isReady = true)
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var appConfigRepository: AppConfigRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )

        setContent {
            LifeAppTheme {
                MainAppLayout(
                    appConfigRepository = appConfigRepository
                )
            }
        }
    }
}

@Composable
fun MainAppLayout(
    appConfigRepository: AppConfigRepository
) {
    var currentScreen by rememberSaveable { mutableStateOf(Screen.HUB) }

    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val isConfigRefreshing by appConfigRepository.isRefreshing.collectAsStateWithLifecycle()
    val configLastUpdated by appConfigRepository.lastUpdatedTime.collectAsStateWithLifecycle()

    // Allows active sub-apps/sub-pages to publish their own title, trailingInfo, isRefreshing, and onRefresh
    var customUiConfig by remember(currentScreen) { mutableStateOf<StandardScreenUiConfig?>(null) }

    LaunchedEffect(Unit) {
        appConfigRepository.loadRemoteConfig()
    }

    BackHandler(enabled = currentScreen != Screen.HUB) {
        currentScreen = Screen.HUB
    }

    val activeUiConfig = when (currentScreen) {
        Screen.HUB -> StandardScreenUiConfig(
            title = Screen.HUB.title,
            trailingInfo = configLastUpdated?.let(DateTimeUtils::formatRefreshLabel),
            isRefreshing = isConfigRefreshing,
            onRefresh = {
                scope.launch {
                    when (val result = appConfigRepository.loadRemoteConfig()) {
                        ConfigLoadResult.Success -> {
                            Toast.makeText(context, "已從 GitHub 重新載入設定", Toast.LENGTH_SHORT).show()
                        }
                        is ConfigLoadResult.Failure -> {
                            Toast.makeText(
                                context,
                                "設定重新載入失敗：${result.message}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        ConfigLoadResult.AlreadyRefreshing -> Unit
                    }
                }
            }
        )
        Screen.WEATHER,
        Screen.TRAFFIC,
        Screen.BUS_SEARCH -> customUiConfig ?: StandardScreenUiConfig(
            title = currentScreen.title,
            trailingInfo = null,
            isRefreshing = false,
            onRefresh = {
                Toast.makeText(context, "此功能開發中，暫未啟用", Toast.LENGTH_SHORT).show()
            }
        )
    }

    StandardScreenScaffold(
        title = activeUiConfig.title,
        trailingInfo = activeUiConfig.trailingInfo,
        isRefreshing = activeUiConfig.isRefreshing,
        onRefresh = activeUiConfig.onRefresh,
        onNavigateToHub = { currentScreen = Screen.HUB },
        showHubButton = currentScreen != Screen.HUB,
        containerColor = BackgroundLight,
        trailingInfoColor = activeUiConfig.trailingInfoColor,
        trailingInfoOverflowFallback = activeUiConfig.trailingInfoOverflowFallback
    ) {
        Crossfade(targetState = currentScreen, label = "ScreenTransition") { screen ->
            when (screen) {
                Screen.HUB -> HubScreen(
                    onNavigate = { target -> currentScreen = target },
                    appConfigRepository = appConfigRepository
                )
                Screen.WEATHER -> {
                    val weatherViewModel: WeatherViewModel = hiltViewModel()
                    WeatherScreen(
                        viewModel = weatherViewModel,
                        onUiConfigChange = { uiConfig ->
                            if (currentScreen == Screen.WEATHER) {
                                customUiConfig = uiConfig
                            }
                        }
                    )
                }
                Screen.TRAFFIC -> {
                    val trafficViewModel: TrafficViewModel = hiltViewModel()
                    TrafficScreen(
                        viewModel = trafficViewModel,
                        onUiConfigChange = { uiConfig ->
                            if (currentScreen == Screen.TRAFFIC) {
                                customUiConfig = uiConfig
                            }
                        }
                    )
                }
                Screen.BUS_SEARCH -> {
                    val transitViewModel: TransitViewModel = hiltViewModel()
                    TransitScreen(
                        viewModel = transitViewModel,
                        onUiConfigChange = { uiConfig ->
                            if (currentScreen == Screen.BUS_SEARCH) {
                                customUiConfig = uiConfig
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun HubScreen(
    onNavigate: (Screen) -> Unit,
    appConfigRepository: AppConfigRepository,
    hubViewModel: HubViewModel = hiltViewModel()
) {
    val config by appConfigRepository.appConfig.collectAsStateWithLifecycle()
    val configError by appConfigRepository.errorMessage.collectAsStateWithLifecycle()
    val isExporting by hubViewModel.isExporting.collectAsStateWithLifecycle()
    val exportMessage by hubViewModel.exportMessage.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(exportMessage) {
        exportMessage?.let { message ->
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            hubViewModel.clearExportMessage()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        configError?.let { errorMsg ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF8E1))
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "⚠️ Remote Config 讀取失敗",
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFE65100),
                        fontSize = 15.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(text = errorMsg, fontSize = 13.sp, color = Color.DarkGray)
                }
            }
        }

        config.globalAnnouncement?.let { announcement ->
            if (announcement.enabled) {
                val (containerColor, titleColor, prefix) = when (announcement.level.lowercase()) {
                    "danger" -> Triple(Color(0xFFFFEBEE), WarningRed, "🚨")
                    "warning" -> Triple(Color(0xFFFFF3E0), Color(0xFFE65100), "⚠️")
                    else -> Triple(PrimaryLightBlue, PrimaryDarkBlue, "📢")
                }
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp),
                    colors = CardDefaults.cardColors(containerColor = containerColor)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "$prefix ${announcement.title}",
                            fontWeight = FontWeight.Bold,
                            color = titleColor,
                            fontSize = 15.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(text = announcement.message, fontSize = 13.sp, color = Color.DarkGray)
                    }
                }
            }
        }

        Text(
            text = "請選擇你想要查看的即時資訊",
            fontSize = 14.sp,
            color = TextGray,
            modifier = Modifier.padding(bottom = 16.dp)
        )

        config.hubScreen.cards.filter { it.enabled }.forEach { card ->
            val targetScreen = when (card.id.lowercase()) {
                "weather" -> Screen.WEATHER
                "traffic" -> Screen.TRAFFIC
                "bus", "bus_search", "transit", "eta" -> Screen.BUS_SEARCH
                else -> null
            }
            val isCardReady = targetScreen?.isReady == true

            MenuCard(
                title = card.title,
                subtitle = if (isCardReady) card.subtitle else "${card.subtitle}（功能開發中，暫未開放）",
                iconText = card.icon,
                badge = if (isCardReady) card.badge else (card.badge ?: "即將推出"),
                enabled = isCardReady,
                onClick = {
                    targetScreen?.takeIf { it.isReady }?.let(onNavigate)
                }
            )
            Spacer(modifier = Modifier.height(12.dp))
        }

        if (config.hubScreen.showDebugTools) {
            Spacer(modifier = Modifier.height(24.dp))

            // ------------------ 🛠️ 臨時偵錯按鈕 (可透過 config.json 隱藏) ------------------
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3E0))
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "🛠️ 開發者偵錯工具",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = Color(0xFFE65100)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Button(
                        onClick = { hubViewModel.exportDatabase() },
                        enabled = !isExporting,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD84315)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (isExporting) "匯出中..." else "匯出 Room DB 到 Android/data/", fontSize = 13.sp)
                    }
                }
            }
            // -----------------------------------------------------------------------------
        }
    }
}

@Composable
fun MenuCard(
    title: String,
    subtitle: String,
    iconText: String,
    badge: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.55f)
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (enabled) Color.White else Color(0xFFF1F3F5)
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = if (enabled) 2.dp else 0.dp)
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .background(
                        color = if (enabled) PrimaryLightBlue else Color(0xFFE0E4E8),
                        shape = RoundedCornerShape(12.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(text = iconText, fontSize = 26.sp)
            }
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (enabled) TextDark else TextGray
                    )
                    badge?.let { b ->
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            color = if (enabled) PrimaryDarkBlue else TextGray,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = b,
                                color = Color.White,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Text(subtitle, fontSize = 13.sp, color = TextGray)
            }
        }
    }
}

@Composable
fun FeaturePlaceholderScreen(
    screen: Screen
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "🚧 ${screen.title}",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = PrimaryDarkBlue
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "此功能模組正在重構開發中，完成後將會開放使用。",
                    fontSize = 14.sp,
                    color = TextGray,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
