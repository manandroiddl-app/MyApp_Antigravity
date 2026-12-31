package com.example.lifeapp.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.lifeapp.core.theme.BackgroundLight
import com.example.lifeapp.core.theme.PrimaryDarkBlue
import com.example.lifeapp.core.theme.TextGray

/**
 * Per-screen or per-page state driving the standardized 3-part app layout:
 * 1) [title] (top-left) and optional [trailingInfo] (top-right, e.g. `更新: yyyyMMdd HH:mm:ss`)
 * 2) Screen body rendered inside the scaffold content area
 * 3) Bottom bar refresh state ([isRefreshing]) and action ([onRefresh])
 */
@Immutable
data class StandardScreenUiConfig(
    val title: String,
    val trailingInfo: String? = null,
    val isRefreshing: Boolean = false,
    val onRefresh: () -> Unit = {},
    val trailingInfoColor: Color = TextGray,
    val trailingInfoOverflowFallback: String? = null
)

/**
 * Standardized 3-part screen scaffold used across the entire app:
 * 1) [StandardTopBar] — White surface with top-left title and optional top-right info
 * 2) Screen body — Content slot
 * 3) [StandardBottomBar] — Flat white bar with bottom-left Refresh button and bottom-right Hub button
 */
@Composable
fun StandardScreenScaffold(
    title: String,
    trailingInfo: String? = null,
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit,
    onNavigateToHub: () -> Unit,
    modifier: Modifier = Modifier,
    showHubButton: Boolean = true,
    containerColor: Color = BackgroundLight,
    trailingInfoColor: Color = TextGray,
    trailingInfoOverflowFallback: String? = null,
    content: @Composable BoxScope.() -> Unit
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            StandardTopBar(
                title = title,
                trailingInfo = trailingInfo,
                trailingInfoColor = trailingInfoColor,
                trailingInfoOverflowFallback = trailingInfoOverflowFallback
            )
        },
        bottomBar = {
            StandardBottomBar(
                isRefreshing = isRefreshing,
                onRefresh = onRefresh,
                onNavigateToHub = onNavigateToHub,
                showHubButton = showHubButton
            )
        },
        containerColor = containerColor,
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            content = content
        )
    }
}

/**
 * Part 1: Standardized Screen Title bar.
 * White surface without heavy border/shadow, PrimaryDarkBlue title on top-left,
 * and optional additional info (e.g. `更新: yyyyMMdd HH:mm:ss`) on top-right.
 */
@Composable
fun StandardTopBar(
    title: String,
    trailingInfo: String? = null,
    modifier: Modifier = Modifier,
    trailingInfoColor: Color = TextGray,
    trailingInfoOverflowFallback: String? = null
) {
    Surface(
        color = Color.White,
        shadowElevation = 0.dp,
        tonalElevation = 0.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.systemBars
                        .union(WindowInsets.displayCutout)
                        .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                )
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            val maxTrailingWidth = maxWidth * 0.5f
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = title,
                    color = PrimaryDarkBlue,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )

                if (!trailingInfo.isNullOrBlank()) {
                    var useFallback by remember(trailingInfo, trailingInfoOverflowFallback) {
                        mutableStateOf(false)
                    }
                    val displayText = if (useFallback && !trailingInfoOverflowFallback.isNullOrBlank()) {
                        trailingInfoOverflowFallback
                    } else {
                        trailingInfo
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = displayText,
                        color = trailingInfoColor,
                        fontSize = 12.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { result ->
                            if (!useFallback &&
                                !trailingInfoOverflowFallback.isNullOrBlank() &&
                                result.hasVisualOverflow
                            ) {
                                useFallback = true
                            }
                        },
                        modifier = Modifier.widthIn(max = maxTrailingWidth)
                    )
                }
            }
        }
    }
}

/**
 * Part 3: Standardized Bottom Navigation Bar.
 * Flat white surface without an obvious border/shadow line between body and bar,
 * with PrimaryDarkBlue + white-text buttons on bottom-left (Refresh) and bottom-right (大目錄).
 */
@Composable
fun StandardBottomBar(
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit,
    onNavigateToHub: () -> Unit,
    modifier: Modifier = Modifier,
    showHubButton: Boolean = true
) {
    Surface(
        color = Color.White,
        shadowElevation = 0.dp,
        tonalElevation = 0.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.systemBars
                        .union(WindowInsets.displayCutout)
                        .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Button(
                onClick = onRefresh,
                enabled = !isRefreshing,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PrimaryDarkBlue,
                    contentColor = Color.White,
                    disabledContainerColor = PrimaryDarkBlue.copy(alpha = 0.85f),
                    disabledContentColor = Color.White
                ),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
            ) {
                if (isRefreshing) {
                    CircularProgressIndicator(
                        color = Color.White,
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isRefreshing) "更新中..." else "重新整理",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            if (showHubButton) {
                Button(
                    onClick = onNavigateToHub,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryDarkBlue,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Home,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "大目錄",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}
