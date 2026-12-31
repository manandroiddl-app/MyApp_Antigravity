package com.example.lifeapp.feature.transit.data.remote.gmb

import com.example.lifeapp.feature.transit.data.sync.fetcher.GmbSyncFetcher
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GmbJsonParsingTest {

    private val gson = Gson()

    @Test
    fun `route listing all response parses HKI KLN and NT route codes`() {
        val json = """
            {
              "type": "Routes-All",
              "version": "1.0",
              "generated_timestamp": "2026-12-31T18:00:00.000+08:00",
              "data": {
                "routes": {
                  "HKI": ["1", "69"],
                  "KLN": ["12", "12A"],
                  "NT": ["1", "101M"]
                },
                "data_timestamp": "2026-12-31T05:00:00.000+08:00"
              }
            }
        """.trimIndent()

        val response = gson.fromJson(json, GmbRouteListAllResponse::class.java)
        assertEquals(listOf("1", "69"), response.data?.routes?.get("HKI"))
        assertEquals(listOf("12", "12A"), response.data?.routes?.get("KLN"))
        assertEquals(listOf("1", "101M"), response.data?.routes?.get("NT"))
        assertEquals("2026-12-31T05:00:00.000+08:00", response.data?.dataTimestamp)
    }

    @Test
    fun `route detail inherits omitted region and route_code on second variant and parses headways`() {
        val json = """
            {
              "type": "Route",
              "version": "1.0",
              "generated_timestamp": "2020-12-28T15:07:55.373+08:00",
              "data": [
                {
                  "region": "HKI",
                  "route_code": "69",
                  "route_id": 2000410,
                  "description_tc": "正常班次",
                  "description_en": "Normal Schedule",
                  "directions": [
                    {
                      "route_seq": 1,
                      "orig_tc": "數碼港",
                      "orig_en": "Cyberport",
                      "dest_tc": "鰂魚涌(船塢里)(循環線)",
                      "dest_en": "Quarry Bay (Shipyard Lane) (Circular)",
                      "remarks_tc": null,
                      "remarks_en": null,
                      "headways": [
                        {
                          "weekdays": [true, true, true, true, true, false, false],
                          "public_holiday": false,
                          "headway_seq": 1,
                          "start_time": "06:30:00",
                          "end_time": "07:00:00",
                          "frequency": 15,
                          "frequency_upper": 20
                        }
                      ],
                      "data_timestamp": "2020-12-23T12:59:10.918+08:00"
                    }
                  ],
                  "data_timestamp": "2020-12-23T12:59:10.918+08:00"
                },
                {
                  "route_id": 2000939,
                  "description_tc": "北角站起載特別班次",
                  "description_en": "Special Departure from North Point Station",
                  "directions": [
                    {
                      "route_seq": 1,
                      "orig_tc": "北角港鐵站",
                      "orig_en": "North Point MTR Station",
                      "dest_tc": "數碼港",
                      "dest_en": "Cyberport",
                      "remarks_tc": "只於繁忙時間行走",
                      "remarks_en": "Peak hours only",
                      "headways": [
                        {
                          "weekdays": [false, false, false, false, false, false, true],
                          "public_holiday": true,
                          "headway_seq": 1,
                          "start_time": "07:50:00",
                          "end_time": null,
                          "frequency": null,
                          "frequency_upper": null
                        }
                      ],
                      "data_timestamp": "2020-12-17T10:26:50.173+08:00"
                    }
                  ],
                  "data_timestamp": "2020-12-17T10:26:50.173+08:00"
                }
              ]
            }
        """.trimIndent()

        val variants = gson.fromJson(json, GmbRouteDetailResponse::class.java).data.orEmpty()
        assertEquals(2, variants.size)

        val (routes1, headways1) = variants[0].toEntities(
            fallbackRegion = "HKI",
            fallbackRouteCode = "69",
            syncStartAt = 1000L
        )
        assertEquals(1, routes1.size)
        assertEquals("GMB", routes1[0].operatorCode)
        assertEquals("MINIBUS", routes1[0].mode)
        assertEquals("HKI", routes1[0].region)
        assertEquals("69", routes1[0].routeNo)
        assertEquals("1", routes1[0].bound)
        assertEquals("2000410", routes1[0].serviceType)
        assertEquals("2000410", routes1[0].apiRouteId)
        assertEquals("0069", routes1[0].sortKey)
        assertTrue(routes1[0].isCircular)
        assertFalse(routes1[0].isSpecial)
        assertFalse(routes1[0].isOvernight)

        assertEquals(1, headways1.size)
        assertEquals("HEADWAY", headways1[0].scheduleType)
        assertEquals(0b0011111, headways1[0].weekdayMask) // Mon..Fri
        assertEquals(false, headways1[0].isPublicHoliday)
        assertEquals("06:30:00", headways1[0].startTime)
        assertEquals("07:00:00", headways1[0].endTime)
        assertEquals(15, headways1[0].freqMin)
        assertEquals(20, headways1[0].freqMax)

        // Second variant omits region and route_code -> must inherit from fallback args.
        val (routes2, headways2) = variants[1].toEntities(
            fallbackRegion = "HKI",
            fallbackRouteCode = "69",
            syncStartAt = 1000L
        )
        assertEquals(1, routes2.size)
        assertEquals("HKI", routes2[0].region)
        assertEquals("69", routes2[0].routeNo)
        assertEquals("2000939", routes2[0].serviceType)
        assertFalse(routes2[0].isCircular)
        assertTrue(routes2[0].isSpecial)
        assertEquals("只於繁忙時間行走", routes2[0].remarksTc)

        assertEquals(1, headways2.size)
        assertEquals(0b1000000, headways2[0].weekdayMask) // Sun
        assertEquals(true, headways2[0].isPublicHoliday)
        assertNull(headways2[0].endTime)
        assertNull(headways2[0].freqMin)
        assertNull(headways2[0].freqMax)
    }

    @Test
    fun `route stop preserves duplicate stop_id on circular route with distinct seq and overrides`() {
        val json = """
            {
              "type": "Route-Stop",
              "version": "1.0",
              "generated_timestamp": "2020-12-28T14:51:23.258+08:00",
              "data": {
                "route_stops": [
                  {
                    "stop_seq": 1,
                    "stop_id": 20003337,
                    "name_tc": "數碼港公共運輸交匯處",
                    "name_en": "Cyberport Public Transport Interchange"
                  },
                  {
                    "stop_seq": 42,
                    "stop_id": 20003337,
                    "name_tc": "數碼港公共運輸交匯處",
                    "name_en": "Cyberport Public Transport Interchange"
                  }
                ],
                "data_timestamp": "2020-12-23T13:23:09.065+08:00"
              }
            }
        """.trimIndent()

        val data = gson.fromJson(json, GmbRouteStopResponse::class.java).data!!
        val mapped = data.routeStops.orEmpty().mapIndexedNotNull { idx, item ->
            item.toEntity(
                routeNo = "69",
                routeSeq = 1,
                routeId = "2000410",
                dataTimestamp = data.dataTimestamp,
                fallbackSeq = idx + 1,
                syncStartAt = 2000L
            )
        }

        assertEquals(2, mapped.size)
        assertEquals(1, mapped[0].seq)
        assertEquals(42, mapped[1].seq)
        assertEquals("20003337", mapped[0].stopId)
        assertEquals("20003337", mapped[1].stopId)
        assertEquals("數碼港公共運輸交匯處", mapped[0].stopNameOverrideTc)
        assertEquals("Cyberport Public Transport Interchange", mapped[0].stopNameOverrideEn)
    }

    @Test
    fun `stop response parses wgs84 coordinates enabled flag and fallback name`() {
        val json = """
            {
              "type": "Stop",
              "version": "1.0",
              "generated_timestamp": "2020-10-07T09:53:17.114+08:00",
              "data": {
                "coordinates": {
                  "wgs84": { "latitude": 22.261913456129104, "longitude": 114.13014951276878 },
                  "hk80": { "latitude": 813678.9998333427, "longitude": 831452.0004168812 }
                },
                "enabled": false,
                "remarks_tc": "臨時遷移",
                "remarks_en": "Temporarily relocated",
                "data_timestamp": "2020-09-24T16:19:19.858+08:00"
              }
            }
        """.trimIndent()

        val stop = gson.fromJson(json, GmbStopResponse::class.java)
            .data!!.toEntity(
                stopId = "20003337",
                fallbackNameTc = "數碼港公共運輸交匯處",
                fallbackNameEn = "Cyberport Public Transport Interchange",
                syncStartAt = 3000L
            )!!

        assertEquals("GMB", stop.operatorCode)
        assertEquals("20003337", stop.stopId)
        assertEquals("MINIBUS", stop.mode)
        assertEquals("數碼港公共運輸交匯處", stop.nameTc)
        assertEquals("Cyberport Public Transport Interchange", stop.nameEn)
        assertEquals(22.261913456129104, stop.lat!!, 0.0000001)
        assertEquals(114.13014951276878, stop.lng!!, 0.0000001)
        assertFalse(stop.enabled)
        assertEquals("臨時遷移", stop.remarksTc)
        assertEquals("Temporarily relocated", stop.remarksEn)
    }

    @Test
    fun `last update responses parse route and stop arrays`() {
        val routeJson = """
            {
              "type": "Last-Update",
              "version": "1.0",
              "data": {
                "data_timestamp": [
                  { "route_id": 2000150, "route_seq": 1, "last_update_date": "2020-09-24T08:33:19.519+08:00" }
                ]
              }
            }
        """.trimIndent()
        val stopJson = """
            {
              "type": "Last-Update",
              "version": "1.0",
              "data": {
                "data_timestamp": [
                  { "stop_id": 20000849, "last_update_date": "2020-09-24T08:24:45.401+08:00" }
                ]
              }
            }
        """.trimIndent()

        val routeUpdate = gson.fromJson(routeJson, GmbLastUpdateRouteResponse::class.java)
        val stopUpdate = gson.fromJson(stopJson, GmbLastUpdateStopResponse::class.java)

        assertEquals(1, routeUpdate.data?.dataTimestamp?.size)
        assertEquals("2020-09-24T08:33:19.519+08:00", routeUpdate.data?.dataTimestamp?.first()?.lastUpdateDate)
        assertEquals(1, stopUpdate.data?.dataTimestamp?.size)
        assertEquals("2020-09-24T08:24:45.401+08:00", stopUpdate.data?.dataTimestamp?.first()?.lastUpdateDate)
    }

    @Test
    fun `formatFailureDetails sorts entries and truncates overflow`() {
        val sample = mapOf(
            "NT|101M" to "429",
            "HKI|69" to "502",
            "KLN|12" to "404"
        )
        assertEquals(
            " [HKI|69(502), KLN|12(404), NT|101M(429)]",
            GmbSyncFetcher.formatFailureDetails(sample, maxItems = 25)
        )
        assertEquals(
            " [HKI|69(502), KLN|12(404), +1 more]",
            GmbSyncFetcher.formatFailureDetails(sample, maxItems = 2)
        )
        assertEquals("", GmbSyncFetcher.formatFailureDetails(emptyMap()))
    }
}
