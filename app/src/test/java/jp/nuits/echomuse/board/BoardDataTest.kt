package jp.nuits.echomuse.board

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class BoardDataTest {

    private val tokyo = BoardRegion(
        prefCode = "130000",
        prefName = "東京都",
        areaCode = "130010",
        areaName = "東京地方",
        cityCode = "1310100",
        cityName = "千代田区",
        tempPointCode = "44132",
        tempPointName = "東京",
    )

    // Trimmed sample in the real JMA forecast schema (Tokyo).
    private val forecastJson = """
    [
      {"publishingOffice":"気象庁","reportDatetime":"2026-12-20T05:00:00+09:00","timeSeries":[
        {"timeDefines":["2026-12-20T05:00:00+09:00","2026-12-21T00:00:00+09:00","2026-12-22T00:00:00+09:00"],
         "areas":[{"area":{"name":"東京地方","code":"130010"},"weatherCodes":["100","200","300"]}]},
        {"timeDefines":["2026-12-20T09:00:00+09:00","2026-12-21T00:00:00+09:00","2026-12-21T09:00:00+09:00"],
         "areas":[{"area":{"name":"東京","code":"44132"},"temps":["8","5","12"]}]}
      ]},
      {"publishingOffice":"気象庁","reportDatetime":"2026-12-20T05:00:00+09:00","timeSeries":[
        {"timeDefines":["2026-12-21T00:00:00+09:00","2026-12-22T00:00:00+09:00","2026-12-23T00:00:00+09:00","2026-12-24T00:00:00+09:00","2026-12-25T00:00:00+09:00","2026-12-26T00:00:00+09:00","2026-12-27T00:00:00+09:00"],
         "areas":[{"area":{"name":"東京都","code":"130000"},"weatherCodes":["100","200","300","201","202","101","100"],"pops":["","10","20","40","50","30","30"]}]},
        {"timeDefines":["2026-12-21T00:00:00+09:00","2026-12-22T00:00:00+09:00","2026-12-23T00:00:00+09:00","2026-12-24T00:00:00+09:00","2026-12-25T00:00:00+09:00","2026-12-26T00:00:00+09:00","2026-12-27T00:00:00+09:00"],
         "areas":[{"area":{"name":"東京","code":"44132"},"tempsMin":["","5","4","6","7","5","4"],"tempsMax":["","12","13","14","13","13","11"]}]}
      ]}
    ]
    """.trimIndent()

    @Test
    fun weeklyForecastMergesShortTermAndWeekly() {
        val days = parseWeeklyForecast(forecastJson, LocalDate.of(2026, 12, 20), tokyo)
        assertEquals(7, days.size)
        // Today comes from the short-term entry.
        assertEquals("20日", days[0].dateLabel)
        assertEquals("日", days[0].weekdayLabel)
        assertEquals("100", days[0].weatherCode)
        assertEquals(8, days[0].tempMax)
        assertNull(days[0].tempMin)
        // Tomorrow: short-term temps (00:00 min / 09:00 max) fill the weekly blanks.
        assertEquals("21日", days[1].dateLabel)
        assertEquals("月", days[1].weekdayLabel)
        assertEquals("200", days[1].weatherCode)
        assertEquals(12, days[1].tempMax)
        assertEquals(5, days[1].tempMin)
        // Later days come from the weekly entry.
        assertEquals("22日", days[2].dateLabel)
        assertEquals(12, days[2].tempMax)
        assertEquals(5, days[2].tempMin)
        assertEquals("26日", days[6].dateLabel)
        assertEquals("101", days[6].weatherCode)
        assertEquals(13, days[6].tempMax)
        assertEquals(5, days[6].tempMin)
    }

    // 5時発表の実データの形: 当日の 00:00 には最高気温と同じ値が入っているだけで、
    // 最低気温の予報ではない。
    @Test
    fun todaysMinimumIsNotTakenFromAnAlreadyPastSlot() {
        val json = """
        [
          {"reportDatetime":"2026-12-23T05:00:00+09:00","timeSeries":[
            {"timeDefines":["2026-12-23T05:00:00+09:00","2026-12-24T00:00:00+09:00"],
             "areas":[{"area":{"name":"東京地方","code":"130010"},"weatherCodes":["100","200"]}]},
            {"timeDefines":["2026-12-23T09:00:00+09:00","2026-12-23T00:00:00+09:00","2026-12-24T00:00:00+09:00","2026-12-24T09:00:00+09:00"],
             "areas":[{"area":{"name":"東京","code":"44132"},"temps":["13","13","6","16"]}]}
          ]}
        ]
        """.trimIndent()
        val days = parseWeeklyForecast(json, LocalDate.of(2026, 12, 23), tokyo)
        assertEquals(13, days[0].tempMax)
        assertNull(days[0].tempMin)
        assertEquals(16, days[1].tempMax)
        assertEquals(6, days[1].tempMin)
    }

    @Test
    fun tempPointAndAreasComeFromTheFeed() {
        assertEquals(RegionOption("44132", "東京"), parseTempPoint(forecastJson))
        val areas = parseForecastAreas(
            forecastJson, "130000",
            setOf("130010", "130020", "130030", "130040", "130000"),
        )
        // The office-wide weekly area is dropped in favour of the finer area.
        assertEquals(listOf(RegionOption("130010", "東京地方")), areas)
    }

    @Test
    fun regionHeadingNamesAreaAndPoint() {
        assertEquals("週間予報（東京都東京地方／気温は東京）", tokyo.heading)
        val singleArea = tokyo.copy(areaCode = "130000", areaName = "東京都")
        assertEquals("週間予報（東京都／気温は東京）", singleArea.heading)
        val noPoint = tokyo.copy(tempPointCode = "", tempPointName = "")
        assertEquals("週間予報（東京都東京地方）", noPoint.heading)
    }

    @Test
    fun areaMasterHierarchy() {
        val body = """
        {"centers":{},
         "offices":{"130000":{"name":"東京都","children":["130010"]}},
         "class10s":{"130010":{"name":"東京地方","parent":"130000","children":["130011"]}},
         "class15s":{"130011":{"name":"東京地方","parent":"130010","children":["1310100","1310200"]}},
         "class20s":{"1310100":{"name":"千代田区","parent":"130011"},"1310200":{"name":"中央区","parent":"130011"}}}
        """.trimIndent()
        val master = parseAreaMaster(body)
        assertEquals(listOf(RegionOption("130000", "東京都")), master.offices)
        assertEquals(
            listOf(RegionOption("130010", "東京地方")),
            master.officeAreas["130000"],
        )
        assertEquals(
            listOf(RegionOption("1310100", "千代田区"), RegionOption("1310200", "中央区")),
            master.areaCities["130010"],
        )
        assertEquals("千代田区", master.cityNames["1310100"])
    }

    @Test
    fun weatherKindMapping() {
        assertEquals(WeatherKind.SUN, weatherKind("100"))
        assertEquals(WeatherKind.SUN_CLOUD, weatherKind("101"))
        assertEquals(WeatherKind.CLOUD, weatherKind("200"))
        assertEquals(WeatherKind.CLOUD_SUN, weatherKind("201"))
        assertEquals(WeatherKind.RAIN, weatherKind("300"))
        assertEquals(WeatherKind.MIXED, weatherKind("340"))
        assertEquals(WeatherKind.SNOW, weatherKind("400"))
        assertEquals(WeatherKind.RAIN, weatherKind("102"))
    }

    private fun warningReport(time: String, kinds: String): String =
        """{"reportDatetime":"$time","infoType":"発表","warning":{"class10Items":[{"areaCode":"130010","kinds":[$kinds]}],"class20Items":[{"areaCode":"1310100","kinds":[$kinds]}]}}"""

    @Test
    fun warningsReplayKeepsOnlyActive() {
        val body = "[" +
            warningReport("2026-12-20T08:00:00+09:00", """{"code":"14","status":"発表"}""") + "," +
            warningReport("2026-12-20T09:00:00+09:00", """{"code":"14","status":"継続"},{"code":"03","status":"発表"}""") + "," +
            warningReport("2026-12-20T10:00:00+09:00", """{"code":"14","status":"解除"}""") +
            "]"
        val w = parseActiveWarnings(body, "1310100", "130010", "千代田区")
        assertEquals(listOf("03"), w.codes)
        assertEquals(BoardAlertLevel.WARNING, w.level)
        assertFalse(w.special)
        assertEquals("千代田区に大雨警報が発表されています", w.text)
        assertEquals(listOf("1310100"), parseWarningCityCodes(body))
    }

    @Test
    fun warningsAdvisoryOnlyAndClearAll() {
        val advisory = "[" +
            warningReport("2026-12-20T08:00:00+09:00", """{"code":"19","status":"発表"}""") +
            "]"
        val w = parseActiveWarnings(advisory, "1310100", "130010", "千代田区")
        assertEquals(BoardAlertLevel.ADVISORY, w.level)
        assertEquals("千代田区に乾燥注意報が発表されています", w.text)

        val cleared = "[" +
            warningReport("2026-12-20T08:00:00+09:00", """{"code":"19","status":"発表"}""") + "," +
            warningReport("2026-12-20T09:00:00+09:00", """{"status":"発表警報・注意報はなし"}""") +
            "]"
        val none = parseActiveWarnings(cleared, "1310100", "130010", "千代田区")
        assertEquals(BoardAlertLevel.NONE, none.level)
        assertNull(none.text)
    }

    private fun warningReportP(time: String, product: String, kinds: String): String =
        """{"reportDatetime":"$time","dataTypeCode":"$product","infoType":"発表","warning":{"class10Items":[{"areaCode":"130010","kinds":[$kinds]}],"class20Items":[{"areaCode":"1310100","kinds":[$kinds]}]}}"""

    @Test
    fun warningsPerProductReplayIsOrderIndependent() {
        // Mirrors the real r8 feed: at the same report time one
        // product keeps a high-seas advisory in effect while another
        // product (announcing for a different area) lists "no
        // warnings" for this city. The other product's "none" must
        // not wipe the first product's advisory, in either order.
        val seas = warningReportP(
            "2026-12-20T10:27:00+09:00", "VPWW58",
            """{"code":"15","status":"継続"}""",
        )
        val other = warningReportP(
            "2026-12-20T10:27:00+09:00", "VPWW60",
            """{"status":"発表警報・注意報はなし"}""",
        )
        for (body in listOf("[$seas,$other]", "[$other,$seas]")) {
            val w = parseActiveWarnings(body, "1310100", "130010", "千代田区")
            assertEquals(listOf("15"), w.codes)
            assertEquals(BoardAlertLevel.ADVISORY, w.level)
            assertEquals("千代田区に波浪注意報が発表されています", w.text)
        }
        // A "none" from the SAME product still clears its own set.
        val cleared = "[" + seas + "," +
            warningReportP(
                "2026-12-20T11:27:00+09:00", "VPWW58",
                """{"status":"発表警報・注意報はなし"}""",
            ) + "," + other + "]"
        val none = parseActiveWarnings(cleared, "1310100", "130010", "千代田区")
        assertEquals(BoardAlertLevel.NONE, none.level)
        assertNull(none.text)
    }

    @Test
    fun warningsSpecialComesFirst() {
        val body = "[" +
            warningReport(
                "2026-12-20T08:00:00+09:00",
                """{"code":"14","status":"発表"},{"code":"32","status":"発表"}""",
            ) + "]"
        val w = parseActiveWarnings(body, "1310100", "130010", "千代田区")
        assertTrue(w.special)
        assertEquals(BoardAlertLevel.WARNING, w.level)
        assertEquals("千代田区に大雨特別警報・強風注意報が発表されています", w.text)
    }

    @Test
    fun geocodeParsing() {
        val body = """{"results":[{"name":"千代田区","latitude":35.68,"longitude":139.69}]}"""
        assertEquals(35.68 to 139.69, parseGeocode(body))
        assertNull(parseGeocode("""{"results":[]}"""))
        assertNull(parseGeocode("""{}"""))
    }

    @Test
    fun geocodePrefectureDisambiguation() {
        // Same-named municipalities in different prefectures: the
        // candidate whose admin1 matches the selected prefecture
        // wins, even when it is not the first result.
        val body = """{"results":[""" +
            """{"name":"府中市","admin1":"広島県","latitude":34.57,"longitude":133.24},""" +
            """{"name":"府中市","admin1":"東京都","latitude":35.67,"longitude":139.48}]}"""
        assertEquals(35.67 to 139.48, parseGeocode(body, "東京都"))
        assertEquals(34.57 to 133.24, parseGeocode(body, "広島県"))
        // No candidate in the selected prefecture: return no
        // coordinates rather than another prefecture's.
        assertNull(parseGeocode(body, "大阪府"))
        // Without a prefecture, the first candidate is used.
        assertEquals(34.57 to 133.24, parseGeocode(body))
    }

    private fun meteoJson(amounts: List<Double>, code: Int): String {
        val times = (0 until amounts.size).joinToString(",") { i ->
            val base = LocalDateTime.of(2026, 12, 20, 18, 0).plusMinutes(15L * i)
            "\"$base\""
        }
        val amts = amounts.joinToString(",")
        val codes = amounts.joinToString(",") { code.toString() }
        return """{"minutely_15":{"time":[$times],"precipitation":[$amts],"weather_code":[$codes]}}"""
    }

    @Test
    fun precipSentences() {
        val now = LocalDateTime.of(2026, 12, 20, 18, 20)
        // All dry for the next 2 hours.
        assertEquals(
            "2時間は雨も雪も降りません",
            buildPrecipText(meteoJson(List(12) { 0.0 }, 3), now),
        )
        // Rain throughout.
        assertEquals(
            "この先2時間、雨が降り続きます",
            buildPrecipText(meteoJson(List(12) { 0.4 }, 61), now),
        )
        // Rain stops: slots 18:00/18:15/18:30 wet, dry from 18:45.
        // Now=18:20 is in the 18:15 slot, so the dry slot is 2 slots ahead (30 min).
        assertEquals(
            "あと約30分で雨がやみます",
            buildPrecipText(meteoJson(listOf(0.4, 0.4, 0.4, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0), 61), now),
        )
        // Snow throughout uses the snow wording.
        assertEquals(
            "この先2時間、雪が降り続きます",
            buildPrecipText(meteoJson(List(12) { 0.4 }, 71), now),
        )
    }

    @Test
    fun boardStalenessBoundary() {
        val t0 = 1_700_000_000_000L
        val full = BoardSnapshot(
            weekly = listOf(BoardDay("20日", "日", "100", 8, 3)),
            precipText = "この先2時間、雨が降り続きます",
            warningText = "千代田区に波浪注意報が発表されています",
            warningLevel = BoardAlertLevel.ADVISORY,
            forecastFetchedAtMs = t0,
            infoFetchedAtMs = t0,
            precipFetchedAtMs = t0,
        )
        // Just fetched: everything stays.
        val fresh = applyBoardStaleness(full, t0 + 60_000L)
        assertFalse(fresh.hidWeekly)
        assertFalse(fresh.hidPrecip)
        assertFalse(fresh.hidWarnings)
        assertEquals(full, fresh.board)
        // Exactly at the 3-hour boundary: still shown (only *over*
        // the limit counts as stale).
        val atLimit = applyBoardStaleness(full, t0 + BOARD_STALE_MS)
        assertFalse(atLimit.hidWeekly)
        assertFalse(atLimit.hidPrecip)
        assertFalse(atLimit.hidWarnings)
        // One millisecond over: every element is hidden.
        val over = applyBoardStaleness(full, t0 + BOARD_STALE_MS + 1)
        assertTrue(over.hidWeekly)
        assertTrue(over.hidPrecip)
        assertTrue(over.hidWarnings)
        assertTrue(over.board.weekly.isEmpty())
        assertNull(over.board.precipText)
        assertNull(over.board.warningText)
        assertEquals(BoardAlertLevel.NONE, over.board.warningLevel)
        assertFalse(over.board.specialWarning)
        // Timestamps still record the last success.
        assertEquals(t0, over.board.forecastFetchedAtMs)
        assertEquals(t0, over.board.infoFetchedAtMs)
    }

    @Test
    fun boardStalenessIsPerElement() {
        val t0 = 1_700_000_000_000L
        val now = t0 + BOARD_STALE_MS + 1
        val mixed = BoardSnapshot(
            weekly = listOf(BoardDay("20日", "日", "100", 8, 3)),
            precipText = "この先2時間、雨が降り続きます",
            warningText = "千代田区に波浪注意報が発表されています",
            warningLevel = BoardAlertLevel.ADVISORY,
            forecastFetchedAtMs = now, // forecast just refreshed
            infoFetchedAtMs = t0, // warnings long stale
            precipFetchedAtMs = t0, // precip long stale
        )
        val r = applyBoardStaleness(mixed, now)
        assertFalse(r.hidWeekly)
        assertTrue(r.hidPrecip)
        assertTrue(r.hidWarnings)
        assertEquals(1, r.board.weekly.size)
        // Never fetched successfully (timestamp 0) counts as stale
        // even when a value is somehow present.
        val never = applyBoardStaleness(
            BoardSnapshot(precipText = "x", precipFetchedAtMs = 0L), now,
        )
        assertTrue(never.hidPrecip)
        // An empty board is a no-op.
        val empty = applyBoardStaleness(BoardSnapshot(), now)
        assertFalse(empty.hidWeekly || empty.hidPrecip || empty.hidWarnings)
    }

    @Test
    fun infoIntervalFollowsBoardRule() {
        assertEquals(15 * 60_000L, infoIntervalMs(LocalDateTime.of(2026, 12, 20, 8, 0)))
        assertEquals(60 * 60_000L, infoIntervalMs(LocalDateTime.of(2026, 12, 20, 12, 0)))
        assertEquals(60 * 60_000L, infoIntervalMs(LocalDateTime.of(2026, 12, 20, 4, 0)))
        assertEquals(15 * 60_000L, infoIntervalMs(LocalDateTime.of(2026, 12, 20, 4, 30)))
    }
}
