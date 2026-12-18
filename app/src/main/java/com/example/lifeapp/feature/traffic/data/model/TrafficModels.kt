package com.example.lifeapp.feature.traffic.data.model

import com.google.gson.annotations.SerializedName

data class TrafficNewsItem(
    @SerializedName("ReferenceDate") val referenceDate: String? = "",
    @SerializedName("MsgText") val chinText: String? = ""
)

data class TrafficUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val trafficNews: List<TrafficNewsItem> = emptyList(),
    val updateTime: String = "",
    val errorMessage: String? = null
)
