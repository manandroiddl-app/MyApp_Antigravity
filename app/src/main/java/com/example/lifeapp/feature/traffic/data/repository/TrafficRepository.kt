package com.example.lifeapp.feature.traffic.data.repository

import android.util.Log
import android.util.Xml
import com.example.lifeapp.core.cache.BaseCacheRepository
import com.example.lifeapp.core.cache.GenericCacheDao
import com.example.lifeapp.core.util.DateTimeUtils
import com.example.lifeapp.feature.traffic.data.api.TdApiService
import com.example.lifeapp.feature.traffic.data.model.TrafficNewsItem
import com.example.lifeapp.feature.traffic.data.model.TrafficUiState
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TrafficRepository @Inject constructor(
    private val tdApiService: TdApiService,
    genericCacheDao: GenericCacheDao,
    gson: Gson
) : BaseCacheRepository<TrafficUiState>(
    genericCacheDao = genericCacheDao,
    gson = gson,
    cacheKey = "TRAFFIC_UI_CACHE",
    clazz = TrafficUiState::class.java
) {

    suspend fun getTrafficCacheState(): TrafficUiState? {
        return loadFromCache()
    }

    suspend fun fetchTrafficNews(): TrafficUiState {
        return try {
            val responseBody = tdApiService.getSpecialTrafficNewsXml()
            val xmlString = responseBody.use { it.string() }

            Log.d("TrafficRepo", "Received Raw Content Length: ${xmlString.length}")

            var newsList = parseTrafficNewsXml(xmlString)

            if (
                newsList.isEmpty() &&
                (
                    xmlString.contains("chinText", ignoreCase = true) ||
                        xmlString.contains("msgText", ignoreCase = true)
                    )
            ) {
                newsList = parseWithRegex(xmlString)
            }

            val nowStr = DateTimeUtils.nowFormatted()

            val finalNewsList = if (newsList.isEmpty()) {
                listOf(
                    TrafficNewsItem(
                        chinText = "現時全港交通大致暢順，運輸署暫無發布特別交通消息。",
                        referenceDate = nowStr
                    )
                )
            } else {
                newsList
            }

            val newState = TrafficUiState(
                isLoading = false,
                isRefreshing = false,
                trafficNews = finalNewsList,
                updateTime = nowStr,
                errorMessage = null
            )

            saveToCache(newState)
            newState
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("TrafficRepo", "Fetch traffic error", e)
            TrafficUiState(
                isLoading = false,
                isRefreshing = false,
                errorMessage = "無法取得交通消息，請檢查網絡連線。"
            )
        }
    }

    private fun parseTrafficNewsXml(xmlData: String): List<TrafficNewsItem> {
        val items = mutableListOf<TrafficNewsItem>()
        if (xmlData.isBlank()) return items

        try {
            val parser: XmlPullParser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(StringReader(xmlData))

            var eventType = parser.eventType
            val currentChinText = StringBuilder()
            val currentRefDate = StringBuilder()
            var currentTagName = ""

            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        val startTag = parser.name ?: ""
                        currentTagName = startTag
                        when {
                            startTag.equals("message", ignoreCase = true) ||
                                startTag.equals("item", ignoreCase = true) -> {
                                currentChinText.setLength(0)
                                currentRefDate.setLength(0)
                            }
                            startTag.equals("chinText", ignoreCase = true) ||
                                startTag.equals("msgText", ignoreCase = true) -> {
                                currentChinText.setLength(0)
                            }
                            startTag.equals("referenceDate", ignoreCase = true) -> {
                                currentRefDate.setLength(0)
                            }
                        }
                    }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                        val text = parser.text ?: ""
                        if (text.isNotEmpty()) {
                            when {
                                currentTagName.equals("chinText", ignoreCase = true) ||
                                    currentTagName.equals("msgText", ignoreCase = true) -> {
                                    currentChinText.append(text)
                                }
                                currentTagName.equals("referenceDate", ignoreCase = true) -> {
                                    currentRefDate.append(text)
                                }
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val endTag = parser.name ?: ""
                        if (
                            endTag.equals("message", ignoreCase = true) ||
                            endTag.equals("item", ignoreCase = true)
                        ) {
                            val chinText = currentChinText.toString().trim()
                            val refDate = currentRefDate.toString().trim()
                            if (chinText.isNotBlank()) {
                                items.add(
                                    TrafficNewsItem(
                                        chinText = chinText,
                                        referenceDate = refDate
                                    )
                                )
                            }
                            currentChinText.setLength(0)
                            currentRefDate.setLength(0)
                        }
                        currentTagName = ""
                    }
                }
                eventType = parser.next()
            }
        } catch (e: Exception) {
            Log.e("TrafficRepo", "XmlPullParser error", e)
        }

        return items
    }

    private fun parseWithRegex(xmlData: String): List<TrafficNewsItem> {
        val items = mutableListOf<TrafficNewsItem>()
        try {
            val regexOptions = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            val textRegex = "<(?:chinText|msgText)>(.*?)</(?:chinText|msgText)>".toRegex(regexOptions)
            val dateRegex = "<referenceDate>(.*?)</referenceDate>".toRegex(regexOptions)

            val textMatches = textRegex.findAll(xmlData).map { it.groupValues[1] }.toList()
            val dateMatches = dateRegex.findAll(xmlData).map { it.groupValues[1] }.toList()

            for (i in textMatches.indices) {
                val text = textMatches[i].trim()
                val date = if (i < dateMatches.size) dateMatches[i].trim() else ""
                if (text.isNotBlank()) {
                    items.add(TrafficNewsItem(chinText = text, referenceDate = date))
                }
            }
        } catch (e: Exception) {
            Log.e("TrafficRepo", "Regex parse error", e)
        }
        return items
    }
}
