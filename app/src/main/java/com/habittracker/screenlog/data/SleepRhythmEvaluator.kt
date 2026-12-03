package com.habittracker.screenlog.data

import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

object SleepRhythmEvaluator {

    fun evaluate(
        date: LocalDate,
        estimate: SleepEstimate,
        mode: RhythmMode,
        modernTargetBedtimeMinutes: Int,
        zone: ZoneId = ZoneId.systemDefault()
    ): SleepTier {
        val bedRelH = toRelativeHour(estimate.sleepStartTime, date, zone)
        val wakeRelH = toRelativeHour(estimate.wakeUpTime, date, zone)
        val durH = estimate.durationMs / 3600000f

        return when (mode) {
            RhythmMode.MODERN -> evaluateModern(bedRelH, durH, modernTargetBedtimeMinutes / 60f)
            RhythmMode.TCM_SEASONAL -> {
                val season = SolarTermHelper.getSeasonInfo(date, zone).season
                evaluateTcm(bedRelH, wakeRelH, durH, season)
            }
        }
    }

    private fun evaluateModern(bedRelH: Float, durH: Float, targetBedH: Float): SleepTier {
        if (durH < 6.0f || bedRelH > targetBedH + 1.0f) {
            return SleepTier.WARN_ORANGE
        }
        if (durH >= 7.5f && bedRelH <= targetBedH) {
            return SleepTier.IDEAL_GREEN
        }
        return SleepTier.BUFFER_BLUE
    }

    private fun evaluateTcm(
        bedRelH: Float,
        wakeRelH: Float,
        durH: Float,
        season: TcmSeason
    ): SleepTier {
        if (durH < 6.0f) return SleepTier.WARN_ORANGE

        return when (season) {
            // Spring / Summer: 夜卧早起 (ideal <= 23:00 sleep & 05:00-07:00 wake; warn > 00:00)
            TcmSeason.SPRING, TcmSeason.SUMMER -> {
                when {
                    bedRelH > 0.0f -> SleepTier.WARN_ORANGE
                    bedRelH <= -1.0f && wakeRelH in 5.0f..7.0f -> SleepTier.IDEAL_GREEN
                    else -> SleepTier.BUFFER_BLUE
                }
            }
            // Autumn: 早卧早起 (ideal <= 22:00 sleep & 05:00-07:00 wake; warn > 23:30)
            TcmSeason.AUTUMN -> {
                when {
                    bedRelH > -0.5f -> SleepTier.WARN_ORANGE
                    bedRelH <= -2.0f && wakeRelH in 5.0f..7.0f && durH >= 6.5f -> SleepTier.IDEAL_GREEN
                    else -> SleepTier.BUFFER_BLUE
                }
            }
            // Winter: 早卧晚起，必待日光 (ideal <= 22:00 sleep & >= 07:00 wake; warn > 23:30)
            TcmSeason.WINTER -> {
                when {
                    bedRelH > -0.5f -> SleepTier.WARN_ORANGE
                    bedRelH <= -2.0f && wakeRelH >= 7.0f && durH >= 7.0f -> SleepTier.IDEAL_GREEN
                    else -> SleepTier.BUFFER_BLUE
                }
            }
        }
    }

    fun getReferenceBedHour(
        mode: RhythmMode,
        modernTargetBedtimeMinutes: Int,
        today: LocalDate = LocalDate.now(),
        zone: ZoneId = ZoneId.systemDefault()
    ): Float {
        return when (mode) {
            RhythmMode.MODERN -> modernTargetBedtimeMinutes / 60f
            RhythmMode.TCM_SEASONAL -> {
                when (SolarTermHelper.getSeasonInfo(today, zone).season) {
                    TcmSeason.SPRING, TcmSeason.SUMMER -> -1.0f // 23:00
                    TcmSeason.AUTUMN, TcmSeason.WINTER -> -2.0f // 22:00
                }
            }
        }
    }

    fun toRelativeHour(
        epochMs: Long,
        targetDate: LocalDate,
        zone: ZoneId = ZoneId.systemDefault()
    ): Float {
        val midnightMs = targetDate.atStartOfDay(zone).toInstant().toEpochMilli()
        return (epochMs - midnightMs) / 3600000f
    }

    fun formatRelativeHour(relHour: Float): String {
        val totalMin = (relHour * 60f).roundToInt()
        val wrapped = ((totalMin % 1440) + 1440) % 1440
        val h = wrapped / 60
        val m = wrapped % 60
        return String.format("%02d:%02d", h, m)
    }

    fun formatRelativeMinutes(relMinutes: Int): String {
        val wrapped = ((relMinutes % 1440) + 1440) % 1440
        return String.format("%02d:%02d", wrapped / 60, wrapped % 60)
    }
}
