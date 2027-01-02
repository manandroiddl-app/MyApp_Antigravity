package com.example.lifeapp.feature.transit.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.lifeapp.core.theme.OutlineVariantLight
import com.example.lifeapp.core.theme.PrimaryBlue
import com.example.lifeapp.core.theme.PrimaryDarkBlue
import com.example.lifeapp.core.theme.PrimaryLightBlue
import com.example.lifeapp.core.theme.TextDark
import com.example.lifeapp.core.theme.TextGray
import com.example.lifeapp.core.ui.FullPageLoading
import com.example.lifeapp.feature.transit.data.local.entity.TransitOperatorEntity
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteEntity
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RouteSearchTabContent(
    uiState: TransitUiState,
    onKeypadCharClick: (Char) -> Unit,
    onFullSearchQueryChange: (String) -> Unit,
    onBackspaceClick: () -> Unit,
    onClearQueryClick: () -> Unit,
    onSearchModeSelect: (RouteSearchMode) -> Unit,
    onOperatorToggle: (String) -> Unit,
    onClearOperators: () -> Unit,
    onRouteClick: (TransitRouteEntity) -> Unit
) {
    val listState = rememberLazyListState()
    var showOperatorSheet by remember { mutableStateOf(false) }
    var fullSearchFieldValue by remember {
        mutableStateOf(
            TextFieldValue(
                text = uiState.searchQuery,
                selection = TextRange(uiState.searchQuery.length)
            )
        )
    }

    val handleFullSearchValueChange: (TextFieldValue) -> Unit = { newValue ->
        val textChanged = newValue.text != fullSearchFieldValue.text
        fullSearchFieldValue = newValue
        if (textChanged) {
            onFullSearchQueryChange(newValue.text)
        }
    }
    val handleClearQuery: () -> Unit = {
        fullSearchFieldValue = TextFieldValue(text = "", selection = TextRange.Zero)
        onClearQueryClick()
    }
    val handleSearchModeSelect: (RouteSearchMode) -> Unit = { mode ->
        if (uiState.searchMode.usesFloatingKeypad && !mode.usesFloatingKeypad) {
            fullSearchFieldValue = TextFieldValue(
                text = uiState.searchQuery,
                selection = TextRange(uiState.searchQuery.length)
            )
        }
        onSearchModeSelect(mode)
    }

    val view = LocalView.current
    val density = LocalDensity.current
    var containerBottomInRootPx by remember { mutableIntStateOf(0) }
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val extraImePaddingDp = remember(imeBottomPx, containerBottomInRootPx, view.height, density) {
        if (imeBottomPx <= 0 || containerBottomInRootPx <= 0) {
            0.dp
        } else {
            val bottomBarHeightPx = (view.height - containerBottomInRootPx).coerceAtLeast(0)
            val overlapPx = (imeBottomPx - bottomBarHeightPx).coerceAtLeast(0)
            with(density) { overlapPx.toDp() }
        }
    }

    LaunchedEffect(uiState.searchQuery, uiState.searchMode, uiState.selectedOperatorCodes) {
        if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
            listState.scrollToItem(0)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                containerBottomInRootPx = (coords.positionInRoot().y + coords.size.height).roundToInt()
            }
            .padding(bottom = extraImePaddingDp)
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            when {
                uiState.isLoadingRoutes -> FullPageLoading()
                !uiState.hasAnyRoutesInDb -> {
                    EmptyStateMessage(
                        message = "暫無路線資料，請按左下角「重新整理」同步"
                    )
                }
                uiState.filteredRoutes.isEmpty() -> {
                    EmptySearchResultState(
                        query = uiState.searchQuery,
                        searchMode = uiState.searchMode,
                        hasOperatorFilter = uiState.selectedOperatorCodes.isNotEmpty(),
                        onSwitchToWildcard = { handleSearchModeSelect(RouteSearchMode.WILDCARD) },
                        onClearQuery = handleClearQuery,
                        onClearOperator = onClearOperators
                    )
                }
                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 8.dp)
                    ) {
                        items(
                            items = uiState.filteredRoutes,
                            key = { it.routeKey }
                        ) { route ->
                            val operatorNameTc = TransitUiStyle.resolveOperatorDisplayName(
                                operatorCode = route.operatorCode,
                                dbNameTc = uiState.operatorsByCode[route.operatorCode]?.nameTc
                            )
                            RouteListItem(
                                route = route,
                                operatorNameTc = operatorNameTc,
                                onClick = { onRouteClick(route) }
                            )
                        }
                    }
                }
            }
        }

        RouteSearchControlPanel(
            searchQuery = uiState.searchQuery,
            fullSearchFieldValue = fullSearchFieldValue,
            searchMode = uiState.searchMode,
            selectedOperatorCodes = uiState.selectedOperatorCodes,
            operatorsByCode = uiState.operatorsByCode,
            digitKeys = uiState.digitKeys,
            letterKeys = uiState.letterKeys,
            otherKeys = uiState.otherKeys,
            onKeypadCharClick = onKeypadCharClick,
            onFullSearchValueChange = handleFullSearchValueChange,
            onBackspaceClick = onBackspaceClick,
            onClearQueryClick = handleClearQuery,
            onSearchModeSelect = handleSearchModeSelect,
            onOpenOperatorSheet = { showOperatorSheet = true }
        )
    }

    if (showOperatorSheet) {
        OperatorFilterBottomSheet(
            operators = uiState.operators,
            availableOperatorCodes = uiState.availableOperatorCodes,
            selectedOperatorCodes = uiState.selectedOperatorCodes,
            onToggle = onOperatorToggle,
            onClearAll = onClearOperators,
            onDismiss = { showOperatorSheet = false }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RouteListItem(
    route: TransitRouteEntity,
    operatorNameTc: String,
    onClick: () -> Unit
) {
    val operatorStyle = TransitUiStyle.operatorMeta(route.operatorCode)
    val routeLabel = TransitUiStyle.resolveRouteDisplayLabel(route, operatorNameTc)
    val routeLabelSize = TransitUiStyle.routeLabelFontSize(route.operatorCode, routeLabel)
    val regionLabel = if (route.operatorCode.equals("GMB", ignoreCase = true)) {
        TransitUiStyle.regionLabel(route.region)
    } else {
        null
    }
    val detailLine = listOfNotNull(
        route.descTc?.trim()?.takeIf { it.isNotEmpty() },
        route.remarksTc?.trim()?.takeIf { it.isNotEmpty() }
    ).joinToString(" · ")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.White)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        // Line 1: Fixed-width route no/name + origin -> destination (larger font)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.width(92.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Text(
                    text = routeLabel,
                    color = PrimaryDarkBlue,
                    fontSize = routeLabelSize,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "${route.origTc} →",
                    color = TextDark,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = route.destTc,
                    color = TextDark,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Line 2: Operator badge + optional GMB region badge + active route flag badges
        Spacer(modifier = Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            TransitBadge(
                text = operatorNameTc,
                containerColor = operatorStyle.containerColor,
                contentColor = operatorStyle.contentColor
            )
            if (regionLabel != null) {
                TransitBadge(
                    text = regionLabel,
                    containerColor = TransitUiStyle.GmbRegionColors.containerColor,
                    contentColor = TransitUiStyle.GmbRegionColors.contentColor
                )
            }
            if (route.isCircular) {
                TransitBadge(
                    text = "循環線",
                    containerColor = TransitUiStyle.CircularColors.containerColor,
                    contentColor = TransitUiStyle.CircularColors.contentColor
                )
            }
            if (route.isOvernight) {
                TransitBadge(
                    text = "通宵線",
                    containerColor = TransitUiStyle.OvernightColors.containerColor,
                    contentColor = TransitUiStyle.OvernightColors.contentColor
                )
            }
            if (route.isSpecial) {
                TransitBadge(
                    text = "特別班次",
                    containerColor = TransitUiStyle.SpecialColors.containerColor,
                    contentColor = TransitUiStyle.SpecialColors.contentColor
                )
            }
        }

        // Line 3: desc_tc · remarks_tc (hidden if both blank)
        if (detailLine.isNotEmpty()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = detailLine,
                color = TextGray,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
    HorizontalDivider(color = OutlineVariantLight)
}

@Composable
internal fun TransitBadge(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(4.dp),
        modifier = modifier
    ) {
        Text(
            text = text,
            color = contentColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun RouteSearchControlPanel(
    searchQuery: String,
    fullSearchFieldValue: TextFieldValue,
    searchMode: RouteSearchMode,
    selectedOperatorCodes: Set<String>,
    operatorsByCode: Map<String, TransitOperatorEntity>,
    digitKeys: List<Char>,
    letterKeys: List<Char>,
    otherKeys: List<Char>,
    onKeypadCharClick: (Char) -> Unit,
    onFullSearchValueChange: (TextFieldValue) -> Unit,
    onBackspaceClick: () -> Unit,
    onClearQueryClick: () -> Unit,
    onSearchModeSelect: (RouteSearchMode) -> Unit,
    onOpenOperatorSheet: () -> Unit
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    var showModeMenu by remember { mutableStateOf(false) }
    var pendingFocusTrigger by remember { mutableIntStateOf(0) }

    LaunchedEffect(searchMode, pendingFocusTrigger) {
        if (searchMode.usesFloatingKeypad) {
            focusManager.clearFocus()
            keyboardController?.hide()
        } else if (pendingFocusTrigger > 0) {
            focusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    val singleOperatorCode = selectedOperatorCodes.singleOrNull()
    val operatorPillLabel = when {
        selectedOperatorCodes.isEmpty() -> "全部"
        singleOperatorCode != null -> {
            val style = TransitUiStyle.operatorMeta(singleOperatorCode)
            if (operatorsByCode.containsKey(singleOperatorCode)) style.shortNameTc else singleOperatorCode
        }
        else -> "已選 ${selectedOperatorCodes.size}"
    }
    val operatorPillContainerColor = when {
        selectedOperatorCodes.isEmpty() -> Color.White
        singleOperatorCode != null -> TransitUiStyle.operatorMeta(singleOperatorCode).containerColor
        else -> PrimaryDarkBlue
    }
    val operatorPillContentColor = when {
        selectedOperatorCodes.isEmpty() -> PrimaryDarkBlue
        singleOperatorCode != null -> TransitUiStyle.operatorMeta(singleOperatorCode).contentColor
        else -> Color.White
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = PrimaryLightBlue,
        tonalElevation = 4.dp,
        shadowElevation = 6.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            // Single compact row: [Input field] [Search mode dropdown] [Operator filter pill]
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp),
                    shape = RoundedCornerShape(8.dp),
                    color = Color.White,
                    border = BorderStroke(1.dp, PrimaryBlue.copy(alpha = 0.25f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 10.dp, end = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (searchMode.usesFloatingKeypad) {
                                Text(
                                    text = searchQuery.ifEmpty { "請輸入路線..." },
                                    color = if (searchQuery.isEmpty()) TextGray else PrimaryDarkBlue,
                                    fontSize = 15.sp,
                                    fontWeight = if (searchQuery.isEmpty()) FontWeight.Normal else FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            } else {
                                BasicTextField(
                                    value = fullSearchFieldValue,
                                    onValueChange = onFullSearchValueChange,
                                    singleLine = true,
                                    textStyle = TextStyle(
                                        color = PrimaryDarkBlue,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium
                                    ),
                                    cursorBrush = SolidColor(PrimaryBlue),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                    keyboardActions = KeyboardActions(
                                        onSearch = {
                                            keyboardController?.hide()
                                        }
                                    ),
                                    decorationBox = { innerTextField ->
                                        Box(contentAlignment = Alignment.CenterStart) {
                                            if (fullSearchFieldValue.text.isEmpty()) {
                                                Text(
                                                    text = "搜尋路線/地點/備註",
                                                    color = TextGray,
                                                    fontSize = 13.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            innerTextField()
                                        }
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .focusRequester(focusRequester)
                                )
                            }
                        }

                        val displayQuery = if (searchMode.usesFloatingKeypad) {
                            searchQuery
                        } else {
                            fullSearchFieldValue.text
                        }
                        if (displayQuery.isNotEmpty()) {
                            IconButton(
                                onClick = onClearQueryClick,
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "清除",
                                    tint = TextGray,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                // Search mode selector pill
                Box {
                    Surface(
                        onClick = { showModeMenu = true },
                        shape = RoundedCornerShape(8.dp),
                        color = Color.White,
                        border = BorderStroke(1.dp, PrimaryBlue.copy(alpha = 0.25f)),
                        modifier = Modifier.height(40.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 8.dp, end = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = searchMode.label,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = PrimaryDarkBlue,
                                maxLines = 1
                            )
                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = "選擇搜尋模式",
                                tint = PrimaryDarkBlue,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = showModeMenu,
                        onDismissRequest = { showModeMenu = false },
                        containerColor = Color.White
                    ) {
                        RouteSearchMode.entries.forEach { mode ->
                            val isSelected = mode == searchMode
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = mode.label,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isSelected) PrimaryBlue else TextDark
                                    )
                                },
                                trailingIcon = if (isSelected) {
                                    {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = null,
                                            tint = PrimaryBlue,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                } else {
                                    null
                                },
                                onClick = {
                                    showModeMenu = false
                                    onSearchModeSelect(mode)
                                    if (!mode.usesFloatingKeypad) {
                                        pendingFocusTrigger++
                                    }
                                }
                            )
                        }
                    }
                }

                // Operator filter pill
                Surface(
                    onClick = onOpenOperatorSheet,
                    shape = RoundedCornerShape(8.dp),
                    color = operatorPillContainerColor,
                    border = if (selectedOperatorCodes.isEmpty()) {
                        BorderStroke(1.dp, PrimaryBlue.copy(alpha = 0.25f))
                    } else {
                        null
                    },
                    modifier = Modifier.height(40.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(start = 8.dp, end = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = operatorPillLabel,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = operatorPillContentColor,
                            maxLines = 1
                        )
                        Icon(
                            imageVector = Icons.Default.ArrowDropDown,
                            contentDescription = "篩選營辦商",
                            tint = operatorPillContentColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            // Floating keypad (shown only in 包含 / 精確 modes)
            if (searchMode.usesFloatingKeypad) {
                if (digitKeys.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(digitKeys, key = { "d_$it" }) { ch ->
                            KeypadCharButton(
                                char = ch,
                                onClick = { onKeypadCharClick(ch) }
                            )
                        }
                    }
                }

                val secondaryKeys = letterKeys + otherKeys
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (secondaryKeys.isNotEmpty()) {
                        LazyRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(secondaryKeys, key = { "l_$it" }) { ch ->
                                KeypadCharButton(
                                    char = ch,
                                    onClick = { onKeypadCharClick(ch) }
                                )
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }

                    Spacer(modifier = Modifier.width(6.dp))

                    Surface(
                        onClick = onBackspaceClick,
                        enabled = searchQuery.isNotEmpty(),
                        shape = RoundedCornerShape(8.dp),
                        color = if (searchQuery.isNotEmpty()) Color.White else Color.White.copy(alpha = 0.5f),
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (searchQuery.isNotEmpty()) {
                                PrimaryBlue.copy(alpha = 0.35f)
                            } else {
                                Color.Transparent
                            }
                        ),
                        modifier = Modifier
                            .height(38.dp)
                            .widthIn(min = 44.dp)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        ) {
                            Text(
                                text = "⌫",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (searchQuery.isNotEmpty()) PrimaryDarkBlue else TextGray
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KeypadCharButton(
    char: Char,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = Color.White,
        border = BorderStroke(1.dp, PrimaryBlue.copy(alpha = 0.3f)),
        modifier = Modifier
            .height(38.dp)
            .widthIn(min = 38.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 10.dp)
        ) {
            Text(
                text = char.toString(),
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = PrimaryDarkBlue,
                maxLines = 1
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OperatorFilterBottomSheet(
    operators: List<TransitOperatorEntity>,
    availableOperatorCodes: Set<String>,
    selectedOperatorCodes: Set<String>,
    onToggle: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit
) {
    val displayedOperators = remember(operators, availableOperatorCodes, selectedOperatorCodes) {
        operators.filter { it.operatorCode in availableOperatorCodes || it.operatorCode in selectedOperatorCodes }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp, top = 4.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "選擇營辦商（可多選）",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = PrimaryDarkBlue
                )
                TextButton(onClick = onDismiss) {
                    Text(
                        text = "完成",
                        fontWeight = FontWeight.Bold,
                        color = PrimaryBlue
                    )
                }
            }
            HorizontalDivider(color = OutlineVariantLight)

            ListItem(
                headlineContent = {
                    Text(
                        text = "全部營辦商",
                        fontWeight = if (selectedOperatorCodes.isEmpty()) FontWeight.Bold else FontWeight.Normal,
                        color = if (selectedOperatorCodes.isEmpty()) PrimaryBlue else TextDark
                    )
                },
                trailingContent = {
                    if (selectedOperatorCodes.isEmpty()) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = PrimaryBlue
                        )
                    }
                },
                modifier = Modifier.clickable { onClearAll() }
            )

            if (displayedOperators.isEmpty()) {
                Text(
                    text = "目前搜尋條件下無符合的營辦商",
                    fontSize = 14.sp,
                    color = TextGray,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 20.dp),
                    textAlign = TextAlign.Center
                )
            } else {
                displayedOperators.forEach { operator ->
                    val isSelected = operator.operatorCode in selectedOperatorCodes
                    val isUnavailable = isSelected && operator.operatorCode !in availableOperatorCodes
                    val style = TransitUiStyle.operatorMeta(operator.operatorCode)
                    ListItem(
                        leadingContent = {
                            TransitBadge(
                                text = operator.operatorCode,
                                containerColor = style.containerColor,
                                contentColor = style.contentColor,
                                modifier = if (isUnavailable) Modifier.alpha(0.55f) else Modifier
                            )
                        },
                        headlineContent = {
                            Text(
                                text = TransitUiStyle.resolveOperatorDisplayName(
                                    operatorCode = operator.operatorCode,
                                    dbNameTc = operator.nameTc
                                ),
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                color = when {
                                    isUnavailable -> TextGray
                                    isSelected -> PrimaryBlue
                                    else -> TextDark
                                }
                            )
                        },
                        supportingContent = if (isUnavailable) {
                            {
                                Text(
                                    text = "(無符合路線)",
                                    fontSize = 12.sp,
                                    color = TextGray
                                )
                            }
                        } else {
                            null
                        },
                        trailingContent = {
                            Checkbox(
                                checked = isSelected,
                                onCheckedChange = null
                            )
                        },
                        modifier = Modifier.clickable { onToggle(operator.operatorCode) }
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyStateMessage(message: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = message,
            color = TextGray,
            fontSize = 14.sp,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun EmptySearchResultState(
    query: String,
    searchMode: RouteSearchMode,
    hasOperatorFilter: Boolean,
    onSwitchToWildcard: () -> Unit,
    onClearQuery: () -> Unit,
    onClearOperator: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = if (query.isNotBlank()) {
                "找不到符合「$query」的路線"
            } else {
                "此營辦商暫無路線資料"
            },
            color = TextGray,
            fontSize = 14.sp,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (searchMode == RouteSearchMode.EXACT && query.isNotBlank()) {
                TextButton(onClick = onSwitchToWildcard) {
                    Text("切換至「包含」", color = PrimaryBlue, fontWeight = FontWeight.Bold)
                }
            }
            if (query.isNotBlank()) {
                TextButton(onClick = onClearQuery) {
                    Text("清除搜尋", color = PrimaryDarkBlue)
                }
            }
            if (hasOperatorFilter) {
                TextButton(onClick = onClearOperator) {
                    Text("全部營辦商", color = PrimaryDarkBlue)
                }
            }
        }
    }
}
