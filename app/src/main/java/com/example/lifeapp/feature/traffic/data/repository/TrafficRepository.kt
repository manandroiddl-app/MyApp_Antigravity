package com.example.lifeapp.feature.traffic.data.repository

import android.util.Log
import android.util.Xml
import com.example.lifeapp.core.cache.BaseCacheRepository
import com.example.lifeapp.core.cache.GenericCacheDao
import com.example.lifeapp.core.util.DateTimeUtils
import com.example.lifeapp.feature.traffic.data.api.TdApiService
import com.example.lifeapp.feature.traffic.data.model.TrafficCacheState
import com.example.lifeapp.feature.traffic.data.model.TrafficNewsItem
import com.example.lifeapp.feature.traffic.data.model.TrafficUiState
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TrafficRepository @Inject constructor(
    private val tdApiService: TdApiService,
    genericCacheDao: GenericCacheDao,
    gson: Gson
) : BaseCacheRepository<TrafficCacheState>(
    genericCacheDao = genericCacheDao,
    gson = gson,
    cacheKey = "TRAFFIC_UI_CACHE",
    clazz = TrafficCacheState::class.java
) {

    private companion object {
        val REGEX_OPTIONS = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        val ITEM_BLOCK_REGEX = "<(message|item)\\b[^>]*>(.*?)</\\1\\s*>".toRegex(REGEX_OPTIONS)
        val MSG_ID_REGEX = "<msgID\\b[^>]*>(.*?)</msgID\\s*>".toRegex(REGEX_OPTIONS)
        val MSG_TEXT_REGEX = "<(chinText|msgText)\\b[^>]*>(.*?)</\\1\\s*>".toRegex(REGEX_OPTIONS)
        val REF_DATE_REGEX = "<referenceDate\\b[^>]*>(.*?)</referenceDate\\s*>".toRegex(REGEX_OPTIONS)
        val CDATA_SECTION_REGEX = Regex("<!\\[CDATA\\[(.*?)]]>", setOf(RegexOption.DOT_MATCHES_ALL))
        val XML_ENTITY_REGEX = Regex("&(lt|gt|quot|apos|amp|#[0-9]+|#[xX][0-9a-fA-F]+);")
    }

    private sealed interface XmlParseResult {
        data class Success(val items: List<TrafficNewsItem>) : XmlParseResult
        data class Failure(val cause: Exception) : XmlParseResult
    }

    suspend fun getTrafficCacheState(): TrafficCacheState? = withContext(Dispatchers.IO) {
        loadFromCache()
    }

    suspend fun fetchTrafficNews(): TrafficUiState = withContext(Dispatchers.IO) {
        try {
            val responseBody = tdApiService.getSpecialTrafficNewsXml()
            val xmlString = responseBody.use { it.string() }

            Log.d("TrafficRepo", "Received Raw Content Length: ${xmlString.length}")

            val newsList = when (val parseResult = parseTrafficNewsXml(xmlString)) {
                is XmlParseResult.Success -> {
                    if (parseResult.items.isNotEmpty()) {
                        parseResult.items
                    } else if (hasMessageTextTag(xmlString)) {
                        parseWithRegex(xmlString)
                    } else {
                        emptyList()
                    }
                }
                is XmlParseResult.Failure -> {
                    val fallbackItems = if (hasMessageTextTag(xmlString)) {
                        parseWithRegex(xmlString)
                    } else {
                        emptyList()
                    }
                    if (fallbackItems.isEmpty()) {
                        return@withContext TrafficUiState(
                            isLoading = false,
                            isRefreshing = false,
                            errorMessage = "無法解析交通消息資料，請稍後再試。"
                        )
                    }
                    fallbackItems
                }
            }

            val nowStr = DateTimeUtils.nowFormatted()

            saveToCache(
                TrafficCacheState(
                    trafficNews = newsList,
                    updateTime = nowStr
                )
            )

            TrafficUiState(
                isLoading = false,
                isRefreshing = false,
                trafficNews = newsList,
                updateTime = nowStr,
                errorMessage = null
            )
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

    private fun hasMessageTextTag(xmlData: String): Boolean {
        return xmlData.contains("chinText", ignoreCase = true) ||
            xmlData.contains("msgText", ignoreCase = true)
    }

    private fun parseTrafficNewsXml(xmlData: String): XmlParseResult {
        if (xmlData.isBlank()) {
            return XmlParseResult.Failure(IllegalArgumentException("Empty XML response"))
        }

        val items = mutableListOf<TrafficNewsItem>()
        return try {
            val parser: XmlPullParser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(StringReader(xmlData))

            var eventType = parser.eventType
            var rootTagName: String? = null
            var insideTextTag = false
            var insideDateTag = false
            var insideIdTag = false
            val currentMsgId = StringBuilder()
            val currentChinText = StringBuilder()
            val currentRefDate = StringBuilder()

            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        val startTag = parser.name ?: ""
                        if (rootTagName == null) {
                            rootTagName = startTag
                            if (startTag.equals("html", ignoreCase = true)) {
                                return XmlParseResult.Failure(
                                    IllegalStateException("Unexpected HTML response instead of XML")
                                )
                            }
                        }
                        when {
                            startTag.equals("message", ignoreCase = true) ||
                                startTag.equals("item", ignoreCase = true) -> {
                                insideTextTag = false
                                insideDateTag = false
                                insideIdTag = false
                                currentMsgId.setLength(0)
                                currentChinText.setLength(0)
                                currentRefDate.setLength(0)
                            }
                            startTag.equals("msgID", ignoreCase = true) -> {
                                insideIdTag = true
                                currentMsgId.setLength(0)
                            }
                            startTag.equals("chinText", ignoreCase = true) ||
                                startTag.equals("msgText", ignoreCase = true) -> {
                                insideTextTag = true
                                currentChinText.setLength(0)
                            }
                            startTag.equals("referenceDate", ignoreCase = true) -> {
                                insideDateTag = true
                                currentRefDate.setLength(0)
                            }
                        }
                    }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                        val text = parser.text ?: ""
                        if (text.isNotEmpty()) {
                            when {
                                insideTextTag -> currentChinText.append(text)
                                insideDateTag -> currentRefDate.append(text)
                                insideIdTag -> currentMsgId.append(text)
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val endTag = parser.name ?: ""
                        when {
                            endTag.equals("msgID", ignoreCase = true) -> {
                                insideIdTag = false
                            }
                            endTag.equals("chinText", ignoreCase = true) ||
                                endTag.equals("msgText", ignoreCase = true) -> {
                                insideTextTag = false
                            }
                            endTag.equals("referenceDate", ignoreCase = true) -> {
                                insideDateTag = false
                            }
                            endTag.equals("message", ignoreCase = true) ||
                                endTag.equals("item", ignoreCase = true) -> {
                                val chinText = currentChinText.toString().trim()
                                val refDate = currentRefDate.toString().trim()
                                val msgId = currentMsgId.toString().trim().takeIf { it.isNotBlank() }
                                if (chinText.isNotBlank()) {
                                    items.add(
                                        TrafficNewsItem(
                                            msgId = msgId,
                                            chinText = chinText,
                                            referenceDate = refDate
                                        )
                                    )
                                }
                                insideTextTag = false
                                insideDateTag = false
                                insideIdTag = false
                                currentMsgId.setLength(0)
                                currentChinText.setLength(0)
                                currentRefDate.setLength(0)
                            }
                        }
                    }
                }
                eventType = parser.next()
            }

            if (rootTagName == null) {
                XmlParseResult.Failure(IllegalStateException("XML document has no root element"))
            } else {
                XmlParseResult.Success(items)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("TrafficRepo", "XmlPullParser error", e)
            XmlParseResult.Failure(e)
        }
    }

    private fun parseWithRegex(xmlData: String): List<TrafficNewsItem> {
        val items = mutableListOf<TrafficNewsItem>()
        try {
            for (blockMatch in ITEM_BLOCK_REGEX.findAll(xmlData)) {
                val block = blockMatch.groupValues[2]
                val rawText = MSG_TEXT_REGEX.find(block)?.groupValues?.get(2) ?: continue
                val text = extractRegexFieldValue(rawText)
                if (text.isBlank()) continue

                val msgId = MSG_ID_REGEX.find(block)?.groupValues?.get(1)
                    ?.let(::extractRegexFieldValue)
                    ?.takeIf { it.isNotBlank() }
                val date = REF_DATE_REGEX.find(block)?.groupValues?.get(1)
                    ?.let(::extractRegexFieldValue)
                    .orEmpty()

                items.add(
                    TrafficNewsItem(
                        msgId = msgId,
                        chinText = text,
                        referenceDate = date
                    )
                )
            }
        } catch (e: Exception) {
            Log.e("TrafficRepo", "Regex parse error", e)
        }
        return items
    }

    private fun extractRegexFieldValue(raw: String): String {
        if (!raw.contains("<![CDATA[")) {
            return unescapeXmlEntities(raw).trim()
        }
        val result = StringBuilder()
        var lastIndex = 0
        for (match in CDATA_SECTION_REGEX.findAll(raw)) {
            if (match.range.first > lastIndex) {
                result.append(unescapeXmlEntities(raw.substring(lastIndex, match.range.first)))
            }
            result.append(match.groupValues[1])
            lastIndex = match.range.last + 1
        }
        if (lastIndex < raw.length) {
            result.append(unescapeXmlEntities(raw.substring(lastIndex)))
        }
        return result.toString().trim()
    }

    private fun unescapeXmlEntities(input: String): String {
        if (!input.contains('&')) return input
        return XML_ENTITY_REGEX.replace(input) { match ->
            val entity = match.groupValues[1]
            when {
                entity == "lt" -> "<"
                entity == "gt" -> ">"
                entity == "quot" -> "\""
                entity == "apos" -> "'"
                entity == "amp" -> "&"
                entity.startsWith("#x") || entity.startsWith("#X") -> {
                    entity.substring(2).toIntOrNull(16)
                        ?.takeIf { Character.isValidCodePoint(it) }
                        ?.let { String(Character.toChars(it)) }
                        ?: match.value
                }
                entity.startsWith("#") -> {
                    entity.substring(1).toIntOrNull(10)
                        ?.takeIf { Character.isValidCodePoint(it) }
                        ?.let { String(Character.toChars(it)) }
                        ?: match.value
                }
                else -> match.value
            }
        }
    }
}
