package com.example.domain.model

import java.util.Calendar
import java.util.TimeZone

enum class DateRangeType(val arabicName: String) {
    TODAY("اليوم"),
    YESTERDAY("أمس"),
    THIS_WEEK("هذا الأسبوع"),
    THIS_MONTH("هذا الشهر"),
    LAST_MONTH("الشهر الماضي"),
    THIS_YEAR("السنة"),
    ALL_TIME("الكل"),
    CUSTOM("مخصص")
}

data class DateRangeBounds(
    val type: DateRangeType,
    val startMillis: Long,
    val endMillis: Long,
    val label: String
)

object DateRangeHelper {
    val CAIRO_TZ: TimeZone = TimeZone.getTimeZone("Africa/Cairo")

    fun getBounds(
        type: DateRangeType,
        customStart: Long = 0L,
        customEnd: Long = Long.MAX_VALUE,
        businessStartHour: Int = 0
    ): DateRangeBounds {
        val cal = Calendar.getInstance(CAIRO_TZ)

        return when (type) {
            DateRangeType.TODAY -> {
                val currentHour = cal.get(Calendar.HOUR_OF_DAY)
                if (currentHour < businessStartHour) {
                    cal.add(Calendar.DAY_OF_YEAR, -1)
                }
                cal.set(Calendar.HOUR_OF_DAY, businessStartHour)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
                val start = cal.timeInMillis

                cal.add(Calendar.DAY_OF_YEAR, 1)
                cal.add(Calendar.MILLISECOND, -1)
                val end = cal.timeInMillis

                DateRangeBounds(type, start, end, "اليوم")
            }
            DateRangeType.YESTERDAY -> {
                val currentHour = cal.get(Calendar.HOUR_OF_DAY)
                if (currentHour < businessStartHour) {
                    cal.add(Calendar.DAY_OF_YEAR, -1)
                }
                cal.add(Calendar.DAY_OF_YEAR, -1)
                cal.set(Calendar.HOUR_OF_DAY, businessStartHour)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
                val start = cal.timeInMillis

                cal.add(Calendar.DAY_OF_YEAR, 1)
                cal.add(Calendar.MILLISECOND, -1)
                val end = cal.timeInMillis

                DateRangeBounds(type, start, end, "أمس")
            }
            DateRangeType.THIS_WEEK -> {
                val currentHour = cal.get(Calendar.HOUR_OF_DAY)
                if (currentHour < businessStartHour) {
                    cal.add(Calendar.DAY_OF_YEAR, -1)
                }
                cal.firstDayOfWeek = Calendar.SATURDAY
                cal.set(Calendar.DAY_OF_WEEK, Calendar.SATURDAY)
                cal.set(Calendar.HOUR_OF_DAY, businessStartHour)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
                val start = cal.timeInMillis

                cal.add(Calendar.DAY_OF_YEAR, 7)
                cal.add(Calendar.MILLISECOND, -1)
                val end = cal.timeInMillis

                DateRangeBounds(type, start, end, "هذا الأسبوع")
            }
            DateRangeType.THIS_MONTH -> {
                val currentHour = cal.get(Calendar.HOUR_OF_DAY)
                if (currentHour < businessStartHour) {
                    cal.add(Calendar.DAY_OF_YEAR, -1)
                }
                cal.set(Calendar.DAY_OF_MONTH, 1)
                cal.set(Calendar.HOUR_OF_DAY, businessStartHour)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
                val start = cal.timeInMillis

                cal.add(Calendar.MONTH, 1)
                cal.add(Calendar.MILLISECOND, -1)
                val end = cal.timeInMillis

                DateRangeBounds(type, start, end, "هذا الشهر")
            }
            DateRangeType.LAST_MONTH -> {
                cal.set(Calendar.DAY_OF_MONTH, 1)
                cal.add(Calendar.MONTH, -1)
                cal.set(Calendar.HOUR_OF_DAY, businessStartHour)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
                val start = cal.timeInMillis

                cal.add(Calendar.MONTH, 1)
                cal.add(Calendar.MILLISECOND, -1)
                val end = cal.timeInMillis

                DateRangeBounds(type, start, end, "الشهر الماضي")
            }
            DateRangeType.THIS_YEAR -> {
                val currentHour = cal.get(Calendar.HOUR_OF_DAY)
                if (currentHour < businessStartHour) {
                    cal.add(Calendar.DAY_OF_YEAR, -1)
                }
                cal.set(Calendar.MONTH, Calendar.JANUARY)
                cal.set(Calendar.DAY_OF_MONTH, 1)
                cal.set(Calendar.HOUR_OF_DAY, businessStartHour)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
                val start = cal.timeInMillis

                cal.add(Calendar.YEAR, 1)
                cal.add(Calendar.MILLISECOND, -1)
                val end = cal.timeInMillis

                DateRangeBounds(type, start, end, "السنة")
            }
            DateRangeType.ALL_TIME -> {
                DateRangeBounds(type, 0L, Long.MAX_VALUE, "جميع الفترات")
            }
            DateRangeType.CUSTOM -> {
                val s = if (customStart > 0) customStart else 0L
                val e = if (customEnd > 0) customEnd else Long.MAX_VALUE
                DateRangeBounds(type, s, e, "فترة مخصصة")
            }
        }
    }
}
