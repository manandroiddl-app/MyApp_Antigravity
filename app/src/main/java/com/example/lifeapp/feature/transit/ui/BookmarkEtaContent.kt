package com.example.lifeapp.feature.transit.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.lifeapp.core.theme.OutlineVariantLight
import com.example.lifeapp.core.theme.PrimaryDarkBlue
import com.example.lifeapp.core.theme.TextDark
import com.example.lifeapp.core.theme.TextGray
import com.example.lifeapp.feature.transit.data.local.entity.TransitOperatorEntity
import com.example.lifeapp.feature.transit.data.local.model.BookmarkWithDetails

@Composable
fun BookmarkEtaTabContent(
    bookmarks: List<BookmarkWithDetails>,
    operatorsByCode: Map<String, TransitOperatorEntity>
) {
    if (bookmarks.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "尚未收藏任何車站",
                color = TextGray,
                fontSize = 14.sp,
                textAlign = TextAlign.Center
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(
            items = bookmarks,
            key = { it.bookmarkId }
        ) { bookmark ->
            BookmarkPlaceholderCard(
                bookmark = bookmark,
                operatorsByCode = operatorsByCode
            )
        }
    }
}

@Composable
private fun BookmarkPlaceholderCard(
    bookmark: BookmarkWithDetails,
    operatorsByCode: Map<String, TransitOperatorEntity>
) {
    val operatorStyle = TransitUiStyle.operatorMeta(bookmark.operatorCode)
    val operatorNameTc = TransitUiStyle.resolveOperatorDisplayName(
        operatorCode = bookmark.operatorCode,
        dbNameTc = operatorsByCode[bookmark.operatorCode]?.nameTc
    )
    val routeTitle = when (bookmark.operatorCode.uppercase()) {
        "HKKF", "SUNFERRY" -> operatorNameTc
        else -> bookmark.routeNo
    }
    val destText = bookmark.destTc?.takeIf { it.isNotBlank() }
        ?: bookmark.snapshotDestTc?.takeIf { it.isNotBlank() }
    val directionText = if (!bookmark.origTc.isNullOrBlank() && destText != null) {
        "${bookmark.origTc} → $destText"
    } else {
        destText.orEmpty()
    }
    val stopName = bookmark.stopNameTc?.takeIf { it.isNotBlank() }
        ?: bookmark.snapshotStopNameTc?.takeIf { it.isNotBlank() }
        ?: bookmark.stopId.takeIf { it.isNotBlank() }
        ?: "整條路線"

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TransitBadge(
                    text = operatorNameTc,
                    containerColor = operatorStyle.containerColor,
                    contentColor = operatorStyle.contentColor
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = routeTitle,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = PrimaryDarkBlue,
                    maxLines = 1
                )
                if (directionText.isNotEmpty()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = directionText,
                        fontSize = 13.sp,
                        color = TextGray,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 8.dp),
                color = OutlineVariantLight
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stopName,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextDark,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                bookmark.customLabel?.takeIf { it.isNotBlank() }?.let { alias ->
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = alias,
                        fontSize = 12.sp,
                        color = TextGray,
                        maxLines = 1
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "即時到站時間將於下一階段接入",
                fontSize = 12.sp,
                color = TextGray
            )
        }
    }
}
