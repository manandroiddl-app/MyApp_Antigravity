package com.example.lifeapp.feature.traffic.data.model

import com.google.gson.annotations.SerializedName

data class TrafficNewsItem(
    @SerializedName("MsgId") val msgId: String? = null,
    // Keep legacy SerializedName values for Room JSON cache backward compatibility.
    @SerializedName("ReferenceDate") val referenceDate: String? = "",
    @SerializedName("MsgText") val chinText: String? = ""
)

data class TrafficCacheState(
    val trafficNews: List<TrafficNewsItem>? = emptyList(),
    val updateTime: String? = ""
)

data class TrafficUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val trafficNews: List<TrafficNewsItem> = emptyList(),
    val updateTime: String = "",
    val errorMessage: String? = null
)
