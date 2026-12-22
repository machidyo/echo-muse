package jp.nuits.echomuse.board

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class CalendarDataTest {
    private val zone: ZoneId = ZoneId.of("Asia/Tokyo")

    // Window: 2026-12-21 00:00 JST .. 2026-12-23 00:00 JST.
    private val winStart: Long =
        LocalDateTime.of(2026, 12, 21, 0, 0).atZone(zone).toInstant().toEpochMilli()
    private val winEnd: Long =
        LocalDateTime.of(2026, 12, 23, 0, 0).atZone(zone).toInstant().toEpochMilli()

    private fun ics(vararg lines: String): String =
        lines.joinToString("\r\n", prefix = "BEGIN:VCALENDAR\r\n", postfix = "\r\nEND:VCALENDAR\r\n")

    @Test
    fun utcEventIsParsed() {
        val body = ics(
            "BEGIN:VEVENT",
            "DTSTART:20261221T093000Z", // 18:30 JST
            "DTEND:20261221T103000Z",
            "SUMMARY:荷物到着予定",
            "END:VEVENT",
        )
        val events = parseIcsEvents(body, winStart, winEnd, zone)
        assertEquals(1, events.size)
        val start = LocalDateTime.of(2026, 12, 21, 18, 30).atZone(zone).toInstant().toEpochMilli()
        assertEquals(start, events[0].startMs)
        assertEquals("荷物到着予定", events[0].summary)
        assertEquals(false, events[0].allDay)
    }

    @Test
    fun tzidEventUsesItsZone() {
        val body = ics(
            "BEGIN:VEVENT",
            "DTSTART;TZID=Asia/Tokyo:20261222T100000",
            "DTEND;TZID=Asia/Tokyo:20261222T110000",
            "SUMMARY:記事公開",
            "END:VEVENT",
        )
        val events = parseIcsEvents(body, winStart, winEnd, zone)
        assertEquals(1, events.size)
        val start = LocalDateTime.of(2026, 12, 22, 10, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(start, events[0].startMs)
    }

    @Test
    fun floatingEventIsLocalTime() {
        val body = ics(
            "BEGIN:VEVENT",
            "DTSTART:20261221T070000",
            "SUMMARY:朝の予定",
            "END:VEVENT",
        )
        val events = parseIcsEvents(body, winStart, winEnd, zone)
        assertEquals(1, events.size)
        // No DTEND: a timed event defaults to one hour.
        assertEquals(3600_000L, events[0].endMs - events[0].startMs)
    }

    @Test
    fun allDayEventUsesDateForm() {
        val body = ics(
            "BEGIN:VEVENT",
            "DTSTART;VALUE=DATE:20261222",
            "DTEND;VALUE=DATE:20261223",
            "SUMMARY:終日の予定",
            "END:VEVENT",
        )
        val events = parseIcsEvents(body, winStart, winEnd, zone)
        assertEquals(1, events.size)
        assertTrue(events[0].allDay)
        assertEquals(24 * 3600_000L, events[0].endMs - events[0].startMs)
    }

    @Test
    fun foldedAndEscapedSummaryIsUnfolded() {
        val body = ics(
            "BEGIN:VEVENT",
            "DTSTART:20261221T000000Z",
            "SUMMARY:長いタイトルは途中で折り",
            " 畳まれる\\, 続き",
            "END:VEVENT",
        )
        val events = parseIcsEvents(body, winStart, winEnd, zone)
        assertEquals(1, events.size)
        assertEquals("長いタイトルは途中で折り畳まれる, 続き", events[0].summary)
    }

    @Test
    fun eventsOutsideWindowAreDropped() {
        val body = ics(
            "BEGIN:VEVENT",
            "DTSTART:20261225T000000Z",
            "SUMMARY:範囲外",
            "END:VEVENT",
            "BEGIN:VEVENT",
            "DTSTART:20261221T150000Z",
            "SUMMARY:範囲内",
            "END:VEVENT",
        )
        val events = parseIcsEvents(body, winStart, winEnd, zone)
        assertEquals(1, events.size)
        assertEquals("範囲内", events[0].summary)
    }

    @Test
    fun durationFormIsHonored() {
        val body = ics(
            "BEGIN:VEVENT",
            "DTSTART:20261221T000000Z",
            "DURATION:PT2H30M",
            "SUMMARY:所要時間つき",
            "END:VEVENT",
        )
        val events = parseIcsEvents(body, winStart, winEnd, zone)
        assertEquals(1, events.size)
        assertEquals((2 * 3600 + 30 * 60) * 1000L, events[0].endMs - events[0].startMs)
    }

    @Test
    fun bucketizeSplitsTodayAndTomorrowAndDropsEnded() {
        val now = LocalDateTime.of(2026, 12, 21, 12, 0)
        fun ms(dt: LocalDateTime) = dt.atZone(zone).toInstant().toEpochMilli()
        val events = listOf(
            // Ended this morning: dropped.
            CalEvent(ms(LocalDateTime.of(2026, 12, 21, 9, 0)), ms(LocalDateTime.of(2026, 12, 21, 10, 0)), "終了済み", false),
            // Later today: kept.
            CalEvent(ms(LocalDateTime.of(2026, 12, 21, 18, 30)), ms(LocalDateTime.of(2026, 12, 21, 19, 0)), "今日の予定", false),
            // Tomorrow: kept in the tomorrow bucket.
            CalEvent(ms(LocalDateTime.of(2026, 12, 22, 10, 0)), ms(LocalDateTime.of(2026, 12, 22, 11, 0)), "明日の予定", false),
            // Day after tomorrow: dropped.
            CalEvent(ms(LocalDateTime.of(2026, 12, 23, 10, 0)), ms(LocalDateTime.of(2026, 12, 23, 11, 0)), "明後日", false),
        )
        val groups = bucketizeCalendarEvents(events, now, zone)
        assertEquals(2, groups.size)
        assertEquals("今日", groups[0].dayLabel)
        assertEquals(listOf("今日の予定"), groups[0].events.map { it.summary })
        assertEquals("明日", groups[1].dayLabel)
        assertEquals(listOf("明日の予定"), groups[1].events.map { it.summary })
    }

    @Test
    fun bucketizeEmptyWhenNothingToShow() {
        val now = LocalDateTime.of(2026, 12, 21, 12, 0)
        assertTrue(bucketizeCalendarEvents(emptyList(), now, zone).isEmpty())
    }

    @Test
    fun bucketizeKeepsInProgressAndAllDayEvents() {
        fun ms(dt: LocalDateTime) = dt.atZone(zone).toInstant().toEpochMilli()
        val events = listOf(
            // In progress (started 11:00, ends 13:00): kept.
            CalEvent(ms(LocalDateTime.of(2026, 12, 21, 11, 0)), ms(LocalDateTime.of(2026, 12, 21, 13, 0)), "進行中", false),
            // Ends exactly at "now": treated as over, dropped.
            CalEvent(ms(LocalDateTime.of(2026, 12, 21, 11, 0)), ms(LocalDateTime.of(2026, 12, 21, 12, 0)), "ちょうど終了", false),
            // All-day: kept for the whole day.
            CalEvent(ms(LocalDateTime.of(2026, 12, 21, 0, 0)), ms(LocalDateTime.of(2026, 12, 22, 0, 0)), "終日予定", true),
        )
        val atNoon = bucketizeCalendarEvents(events, LocalDateTime.of(2026, 12, 21, 12, 0), zone)
        assertEquals(1, atNoon.size)
        assertEquals(listOf("進行中", "終日予定"), atNoon[0].events.map { it.summary })
        // Late in the evening the timed event is long over, but the
        // all-day event is still displayed.
        val atNight = bucketizeCalendarEvents(events, LocalDateTime.of(2026, 12, 21, 23, 30), zone)
        assertEquals(1, atNight.size)
        assertEquals(listOf("終日予定"), atNight[0].events.map { it.summary })
    }

    @Test
    fun bucketizeAllTimedPassedReadsEmptyToday() {
        fun ms(dt: LocalDateTime) = dt.atZone(zone).toInstant().toEpochMilli()
        val now = LocalDateTime.of(2026, 12, 21, 12, 0)
        val events = listOf(
            // Both of today's timed events have already ended.
            CalEvent(ms(LocalDateTime.of(2026, 12, 21, 9, 0)), ms(LocalDateTime.of(2026, 12, 21, 10, 0)), "朝の予定", false),
            CalEvent(ms(LocalDateTime.of(2026, 12, 21, 10, 30)), ms(LocalDateTime.of(2026, 12, 21, 11, 30)), "昼前の予定", false),
            CalEvent(ms(LocalDateTime.of(2026, 12, 22, 10, 0)), ms(LocalDateTime.of(2026, 12, 22, 11, 0)), "明日の予定", false),
        )
        val groups = bucketizeCalendarEvents(events, now, zone)
        // No "今日" group at all: the 今日 tab reads 今日の予定無し
        // and tomorrow's events sit behind the 明日 tab.
        assertEquals(1, groups.size)
        assertEquals("明日", groups[0].dayLabel)
        val display = calendarCardDisplay(CalendarFetchStatus.OK, groups, now.toLocalDate())
        assertTrue(display is CalendarCardDisplay.Events)
        assertEquals(groups, (display as CalendarCardDisplay.Events).groups)
        val todayTab = calendarTabDisplay(groups, now.toLocalDate(), now.toLocalDate())
        assertTrue(todayTab is CalendarTabDisplay.Empty)
        assertEquals("今日の予定無し", (todayTab as CalendarTabDisplay.Empty).label)
        val tomorrowTab = calendarTabDisplay(groups, now.toLocalDate().plusDays(1), now.toLocalDate())
        assertTrue(tomorrowTab is CalendarTabDisplay.Events)
        assertEquals("明日の予定", (tomorrowTab as CalendarTabDisplay.Events).group.events[0].summary)
    }

    @Test
    fun cardDisplayFollowsFetchStatus() {
        val today = LocalDateTime.of(2026, 12, 21, 12, 0).toLocalDate()
        fun ms(dt: LocalDateTime) = dt.atZone(zone).toInstant().toEpochMilli()
        val todayGroup = CalDayGroup(
            "今日", today,
            listOf(CalEvent(ms(LocalDateTime.of(2026, 12, 21, 18, 30)), ms(LocalDateTime.of(2026, 12, 21, 19, 0)), "今日の予定", false)),
        )
        val tomorrowGroup = CalDayGroup(
            "明日", today.plusDays(1),
            listOf(CalEvent(ms(LocalDateTime.of(2026, 12, 22, 10, 0)), ms(LocalDateTime.of(2026, 12, 22, 11, 0)), "明日の予定", false)),
        )
        // Not configured / not resolved yet: hidden, whatever the buckets.
        assertEquals(CalendarCardDisplay.Hidden, calendarCardDisplay(CalendarFetchStatus.NOT_CONFIGURED, listOf(todayGroup), today))
        assertEquals(CalendarCardDisplay.Hidden, calendarCardDisplay(CalendarFetchStatus.PENDING, emptyList(), today))
        // Failed fetch: the failure row, never stale events.
        assertEquals(CalendarCardDisplay.FetchFailed, calendarCardDisplay(CalendarFetchStatus.FAILED, emptyList(), today))
        assertEquals(CalendarCardDisplay.FetchFailed, calendarCardDisplay(CalendarFetchStatus.FAILED, listOf(todayGroup), today))
        // Fresh fetch, nothing at all: the events frame; both tabs
        // read as their day's empty label.
        val empty = calendarCardDisplay(CalendarFetchStatus.OK, emptyList(), today)
        assertTrue(empty is CalendarCardDisplay.Events && empty.groups.isEmpty())
        // Fresh fetch, tomorrow only: 今日 tab is empty, 明日 tab
        // carries the events.
        val tomorrowOnly = calendarCardDisplay(CalendarFetchStatus.OK, listOf(tomorrowGroup), today)
        assertTrue(tomorrowOnly is CalendarCardDisplay.Events && tomorrowOnly.groups == listOf(tomorrowGroup))
        // Fresh fetch with today's events.
        val withToday = calendarCardDisplay(CalendarFetchStatus.OK, listOf(todayGroup, tomorrowGroup), today)
        assertTrue(withToday is CalendarCardDisplay.Events && withToday.groups.size == 2)
    }

    @Test
    fun tabDisplayFollowsSelection() {
        val today = LocalDate.of(2026, 12, 21)
        val tomorrow = today.plusDays(1)
        fun ms(dt: LocalDateTime) = dt.atZone(zone).toInstant().toEpochMilli()
        val todayGroup = CalDayGroup(
            "今日", today,
            listOf(CalEvent(ms(LocalDateTime.of(2026, 12, 21, 18, 30)), ms(LocalDateTime.of(2026, 12, 21, 19, 0)), "今日の予定", false)),
        )
        val tomorrowGroup = CalDayGroup(
            "明日", tomorrow,
            listOf(CalEvent(ms(LocalDateTime.of(2026, 12, 22, 10, 0)), ms(LocalDateTime.of(2026, 12, 22, 11, 0)), "明日の予定", false)),
        )
        // Each tab shows its own day only.
        val t1 = calendarTabDisplay(listOf(todayGroup, tomorrowGroup), today, today)
        assertTrue(t1 is CalendarTabDisplay.Events && t1.group == todayGroup)
        val t2 = calendarTabDisplay(listOf(todayGroup, tomorrowGroup), tomorrow, today)
        assertTrue(t2 is CalendarTabDisplay.Events && t2.group == tomorrowGroup)
        // Empty days read with the day's own label.
        val e1 = calendarTabDisplay(listOf(tomorrowGroup), today, today)
        assertTrue(e1 is CalendarTabDisplay.Empty && e1.label == "今日の予定無し")
        val e2 = calendarTabDisplay(listOf(todayGroup), tomorrow, today)
        assertTrue(e2 is CalendarTabDisplay.Empty && e2.label == "明日の予定無し")
        val e3 = calendarTabDisplay(emptyList(), tomorrow, today)
        assertTrue(e3 is CalendarTabDisplay.Empty && e3.label == "明日の予定無し")
    }

    @Test
    fun timeLabels() {
        val dayStart = LocalDateTime.of(2026, 12, 21, 0, 0).atZone(zone).toInstant().toEpochMilli()
        fun ms(dt: LocalDateTime) = dt.atZone(zone).toInstant().toEpochMilli()
        val timed = CalEvent(
            ms(LocalDateTime.of(2026, 12, 21, 18, 30)),
            ms(LocalDateTime.of(2026, 12, 21, 19, 0)),
            "x", false,
        )
        assertEquals("18:30–19:00", calendarTimeLabel(timed, dayStart, zone))
        val allDay = timed.copy(allDay = true)
        assertEquals("終日", calendarTimeLabel(allDay, dayStart, zone))
        val carried = CalEvent(
            ms(LocalDateTime.of(2026, 12, 20, 20, 0)),
            ms(LocalDateTime.of(2026, 12, 21, 20, 0)),
            "x", false,
        )
        assertEquals("前日〜20:00", calendarTimeLabel(carried, dayStart, zone))
    }

    @Test
    fun timeRangeLabels() {
        val dayStart = LocalDateTime.of(2026, 12, 21, 0, 0).atZone(zone).toInstant().toEpochMilli()
        fun ms(dt: LocalDateTime) = dt.atZone(zone).toInstant().toEpochMilli()
        fun ev(sh: Int, sm: Int, eh: Int, em: Int, endDay: Int = 21) = CalEvent(
            ms(LocalDateTime.of(2026, 12, 21, sh, sm)),
            ms(LocalDateTime.of(2026, 12, endDay, eh, em)),
            "x", false,
        )
        // The user's example shape: start and end on the same day.
        assertEquals("10:47–12:00", calendarTimeLabel(ev(10, 47, 12, 0), dayStart, zone))
        // An exclusive end exactly at midnight reads as 24:00.
        assertEquals("10:00–24:00", calendarTimeLabel(ev(10, 0, 0, 0, 22), dayStart, zone))
        // An end past midnight is marked as the next day's.
        assertEquals("23:30–翌0:30", calendarTimeLabel(ev(23, 30, 0, 30, 22), dayStart, zone))
    }

    @Test
    fun icsUrlSchemeAndShapeChecks() {
        assertEquals(null, checkIcsUrl("https://example.com/cal/basic.ics"))
        assertEquals(null, checkIcsUrl("https://calendar.google.com/calendar/basic.ics"))
        assertEquals(IcsUrlReject.NOT_HTTPS, checkIcsUrl("http://example.com/basic.ics"))
        assertEquals(IcsUrlReject.NOT_HTTPS, checkIcsUrl("file:///etc/passwd"))
        assertEquals(IcsUrlReject.NOT_HTTPS, checkIcsUrl("example.com/basic.ics"))
        assertEquals(
            IcsUrlReject.HAS_USER_INFO,
            checkIcsUrl("https://user:pass@example.com/basic.ics"),
        )
        assertEquals(IcsUrlReject.MALFORMED, checkIcsUrl("https://"))
        assertEquals(IcsUrlReject.MALFORMED, checkIcsUrl("https://exa mple.com/basic.ics"))
    }

    @Test
    fun icsUrlLiteralHostChecks() {
        assertEquals(IcsUrlReject.NON_PUBLIC_HOST, checkIcsUrl("https://192.168.1.1/basic.ics"))
        assertEquals(IcsUrlReject.NON_PUBLIC_HOST, checkIcsUrl("https://127.0.0.1/basic.ics"))
        assertEquals(IcsUrlReject.NON_PUBLIC_HOST, checkIcsUrl("https://10.0.0.5/basic.ics"))
        assertEquals(IcsUrlReject.NON_PUBLIC_HOST, checkIcsUrl("https://[::1]/basic.ics"))
        // 203.0.113.0/24 (TEST-NET-3) is not among the ranges the
        // policy excludes, so a literal there passes the input
        // check; DNS names are classified at fetch time instead.
        assertEquals(null, checkIcsUrl("https://203.0.113.10/basic.ics"))
    }

    @Test
    fun publicIpClassification() {
        fun ip(vararg b: Int) = java.net.InetAddress.getByAddress(b.map { it.toByte() }.toByteArray())
        assertTrue(isPublicInetAddress(ip(8, 8, 8, 8)))
        assertTrue(!isPublicInetAddress(ip(192, 168, 1, 1)))
        assertTrue(!isPublicInetAddress(ip(127, 0, 0, 1)))
        assertTrue(!isPublicInetAddress(ip(169, 254, 10, 1)))
        assertTrue(!isPublicInetAddress(ip(172, 16, 5, 5)))
        assertTrue(!isPublicInetAddress(ip(100, 64, 1, 1)))
        assertTrue(!isPublicInetAddress(ip(0, 0, 0, 0)))
        val loop6 = java.net.InetAddress.getByAddress(
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1),
        )
        assertTrue(!isPublicInetAddress(loop6))
        val fe80 = java.net.InetAddress.getByAddress(
            byteArrayOf(0xFE.toByte(), 0x80.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1),
        )
        assertTrue(!isPublicInetAddress(fe80))
        val global6 = java.net.InetAddress.getByName("2606:4700:4700::1111")
        assertTrue(isPublicInetAddress(global6))
    }

    @Test
    fun icsUrlListLimits() {
        val one = "https://example.com/basic.ics"
        val okTwo = validateCalendarUrlsText("$one\nhttps://example.org/a.ics")
        assertTrue(okTwo is IcsUrlsValidation.Ok)
        assertEquals(2, (okTwo as IcsUrlsValidation.Ok).urls.size)
        // Empty input is a valid "clear".
        assertTrue(validateCalendarUrlsText("") is IcsUrlsValidation.Ok)
        // Blank lines and padding do not count.
        assertTrue(validateCalendarUrlsText("\n  $one  \n\n") is IcsUrlsValidation.Ok)

        val eleven = (1..11).joinToString("\n") { "https://example.com/$it.ics" }
        assertEquals(
            IcsUrlReject.TOO_MANY_LINES,
            (validateCalendarUrlsText(eleven) as IcsUrlsValidation.Ng).reason,
        )
        val longLine = "https://example.com/" + "a".repeat(2048)
        assertEquals(
            IcsUrlReject.LINE_TOO_LONG,
            (validateCalendarUrlsText(longLine) as IcsUrlsValidation.Ng).reason,
        )
        // Five individually-legal lines whose total exceeds 8000.
        val fiveLong = (1..5).joinToString("\n") { "https://example.com/" + "b".repeat(1700) }
        assertEquals(
            IcsUrlReject.TOTAL_TOO_LONG,
            (validateCalendarUrlsText(fiveLong) as IcsUrlsValidation.Ng).reason,
        )
        // A single bad line rejects the whole input (no truncation).
        assertEquals(
            IcsUrlReject.NOT_HTTPS,
            (validateCalendarUrlsText("$one\nhttp://example.com/x.ics") as IcsUrlsValidation.Ng).reason,
        )
    }
}
