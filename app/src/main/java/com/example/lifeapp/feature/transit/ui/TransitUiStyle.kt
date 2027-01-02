package com.example.lifeapp.feature.transit.ui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.example.lifeapp.core.theme.PrimaryDarkBlue
import com.example.lifeapp.core.theme.PrimaryLightBlue
import com.example.lifeapp.feature.transit.data.local.entity.TransitRouteEntity

@Immutable
data class OperatorBadgeStyle(
    val containerColor: Color,
    val contentColor: Color,
    val fallbackNameTc: String,
    val shortNameTc: String
)

@Immutable
data class BadgeColors(
    val containerColor: Color,
    val contentColor: Color
)

object TransitUiStyle {

    private val KmbStyle = OperatorBadgeStyle(
        containerColor = Color(0xFFB71C1C),
        contentColor = Color.White,
        fallbackNameTc = "九巴 / 龍運",
        shortNameTc = "九巴"
    )
    private val CtbStyle = OperatorBadgeStyle(
        containerColor = Color(0xFFF9A825),
        contentColor = Color(0xFF212121),
        fallbackNameTc = "城巴",
        shortNameTc = "城巴"
    )
    private val NlbStyle = OperatorBadgeStyle(
        containerColor = Color(0xFFC8E6C9),
        contentColor = Color(0xFF1B5E20),
        fallbackNameTc = "新大嶼山巴士",
        shortNameTc = "嶼巴"
    )
    private val GmbStyle = OperatorBadgeStyle(
        containerColor = Color(0xFF1B5E20),
        contentColor = Color.White,
        fallbackNameTc = "專線小巴",
        shortNameTc = "小巴"
    )
    private val MtrbStyle = OperatorBadgeStyle(
        containerColor = Color(0xFFBBDEFB),
        contentColor = Color(0xFF0D47A1),
        fallbackNameTc = "港鐵巴士",
        shortNameTc = "鐵巴"
    )
    private val MtrStyle = OperatorBadgeStyle(
        containerColor = Color(0xFF0D47A1),
        contentColor = Color.White,
        fallbackNameTc = "港鐵",
        shortNameTc = "港鐵"
    )
    private val LrtStyle = OperatorBadgeStyle(
        containerColor = Color(0xFFE65100),
        contentColor = Color.White,
        fallbackNameTc = "輕鐵",
        shortNameTc = "輕鐵"
    )
    private val HkkfStyle = OperatorBadgeStyle(
        containerColor = Color(0xFFE1BEE7),
        contentColor = Color(0xFF4A148C),
        fallbackNameTc = "港九小輪",
        shortNameTc = "港九"
    )
    private val SunFerryStyle = OperatorBadgeStyle(
        containerColor = Color(0xFF4A148C),
        contentColor = Color.White,
        fallbackNameTc = "新渡輪",
        shortNameTc = "新渡輪"
    )

    val GmbRegionColors = BadgeColors(
        containerColor = Color(0xFFE8F5E9),
        contentColor = Color(0xFF2E7D32)
    )
    val CircularColors = BadgeColors(
        containerColor = Color(0xFFE0F2F1),
        contentColor = Color(0xFF00695C)
    )
    val OvernightColors = BadgeColors(
        containerColor = Color(0xFFEDE7F6),
        contentColor = Color(0xFF4527A0)
    )
    val SpecialColors = BadgeColors(
        containerColor = Color(0xFFFFE0B2),
        contentColor = Color(0xFFE65100)
    )

    fun operatorMeta(operatorCode: String): OperatorBadgeStyle = when (operatorCode.uppercase()) {
        "KMB" -> KmbStyle
        "CTB" -> CtbStyle
        "NLB" -> NlbStyle
        "GMB" -> GmbStyle
        "MTRB" -> MtrbStyle
        "MTR" -> MtrStyle
        "LRT" -> LrtStyle
        "HKKF" -> HkkfStyle
        "SUNFERRY" -> SunFerryStyle
        else -> OperatorBadgeStyle(
            containerColor = PrimaryLightBlue,
            contentColor = PrimaryDarkBlue,
            fallbackNameTc = operatorCode,
            shortNameTc = operatorCode
        )
    }

    fun resolveOperatorDisplayName(operatorCode: String, dbNameTc: String?): String {
        return dbNameTc?.trim()?.takeIf { it.isNotEmpty() }
            ?: operatorMeta(operatorCode).fallbackNameTc
    }

    fun regionLabel(region: String?): String? = when (region?.trim()?.uppercase()) {
        "HKI" -> "港島"
        "KLN" -> "九龍"
        "NT" -> "新界"
        else -> null
    }

    fun resolveRouteDisplayLabel(
        route: TransitRouteEntity,
        operatorNameTc: String
    ): String = when (route.operatorCode.uppercase()) {
        "MTR" -> route.descTc
            ?.substringBefore(" (")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: route.routeNo
        "HKKF" -> operatorNameTc.trim().ifEmpty { HkkfStyle.fallbackNameTc }
        "SUNFERRY" -> operatorNameTc.trim().ifEmpty { SunFerryStyle.fallbackNameTc }
        else -> route.routeNo
    }

    fun routeLabelFontSize(operatorCode: String, label: String): TextUnit {
        return when {
            operatorCode.uppercase() in setOf("MTR", "HKKF", "SUNFERRY") ->
                if (label.length >= 5) 16.sp else 19.sp
            label.length <= 3 -> 26.sp
            label.length == 4 -> 24.sp
            label.length == 5 -> 21.sp
            label.length == 6 -> 18.sp
            else -> 15.sp
        }
    }
}
