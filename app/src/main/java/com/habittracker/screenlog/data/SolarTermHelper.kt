package com.habittracker.screenlog.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.floor
import kotlin.math.sin

/**
 * Pure offline astronomical calculator for the Four Starts (四立: 立春/立夏/立秋/立冬)
 * using Jean Meeus's apparent solar longitude algorithm (sub-15-minute accuracy, 1900–2100).
 */
object SolarTermHelper {

    private data class YearFourStarts(
        val liChun: LocalDate,
        val liXia: LocalDate,
        val liQiu: LocalDate,
        val liDong: LocalDate
    )

    private val cache = mutableMapOf<Int, YearFourStarts>()

    fun getSeasonInfo(date: LocalDate, zone: ZoneId = ZoneId.systemDefault()): SeasonInfo {
        val terms = getYearTerms(date.year, zone)
        return when {
            date.isBefore(terms.liChun) -> {
                val prev = getYearTerms(date.year - 1, zone)
                SeasonInfo(TcmSeason.WINTER, prev.liDong)
            }
            date.isBefore(terms.liXia) -> SeasonInfo(TcmSeason.SPRING, terms.liChun)
            date.isBefore(terms.liQiu) -> SeasonInfo(TcmSeason.SUMMER, terms.liXia)
            date.isBefore(terms.liDong) -> SeasonInfo(TcmSeason.AUTUMN, terms.liQiu)
            else -> SeasonInfo(TcmSeason.WINTER, terms.liDong)
        }
    }

    @Synchronized
    private fun getYearTerms(year: Int, zone: ZoneId): YearFourStarts {
        cache[year]?.let { return it }
        val computed = YearFourStarts(
            liChun = findTermDate(year, 315.0, 2, 4, zone),
            liXia = findTermDate(year, 45.0, 5, 5, zone),
            liQiu = findTermDate(year, 135.0, 8, 7, zone),
            liDong = findTermDate(year, 225.0, 11, 7, zone)
        )
        cache[year] = computed
        return computed
    }

    private fun findTermDate(
        year: Int,
        targetLonDeg: Double,
        approxMonth: Int,
        approxDay: Int,
        zone: ZoneId
    ): LocalDate {
        var jd = julianDayUtc(year, approxMonth, approxDay.toDouble())
        for (i in 0 until 8) {
            val lon = apparentSolarLongitudeDeg(jd)
            var diff = (lon - targetLonDeg + 180.0) % 360.0 - 180.0
            if (diff < -180.0) diff += 360.0
            jd -= diff / 0.985647
        }
        // Convert Julian Day (TT) to Unix epoch seconds (subtract ~70s Delta-T for 2020s–2030s)
        val epochSec = ((jd - 2440587.5) * 86400.0 - 70.0).toLong()
        return Instant.ofEpochSecond(epochSec).atZone(zone).toLocalDate()
    }

    private fun apparentSolarLongitudeDeg(jd: Double): Double {
        val t = (jd - 2451545.0) / 36525.0
        val l0 = normalizeDeg(280.46646 + 36000.76983 * t + 0.0003032 * t * t)
        val m = normalizeDeg(357.52911 + 35999.05029 * t - 0.0001537 * t * t)
        val mRad = Math.toRadians(m)
        val c = (1.914602 - 0.004817 * t - 0.000014 * t * t) * sin(mRad) +
            (0.019993 - 0.000101 * t) * sin(2.0 * mRad) +
            0.000289 * sin(3.0 * mRad)
        val trueLon = l0 + c
        val omega = 125.04 - 1934.136 * t
        return normalizeDeg(trueLon - 0.00569 - 0.00478 * sin(Math.toRadians(omega)))
    }

    private fun julianDayUtc(year: Int, month: Int, day: Double): Double {
        var y = year
        var m = month
        if (m <= 2) {
            y -= 1
            m += 12
        }
        val a = y / 100
        val b = 2 - a + a / 4
        return floor(365.25 * (y + 4716)) + floor(30.6001 * (m + 1)) + day + b - 1524.5
    }

    private fun normalizeDeg(deg: Double): Double {
        val r = deg % 360.0
        return if (r < 0.0) r + 360.0 else r
    }
}
