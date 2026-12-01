package com.patient.io.util;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 临床 24 小时出入量统计日计算工具。
 * 默认遵循医院主流「7-7 制」（当日 07:00 ~ 次日 07:00），也支持按病区配置为 00:00（自然日）或 08:00。
 */
public final class ClinicalDateUtil {

    public static final int DEFAULT_CUTOFF_HOUR = 7;

    private static final DateTimeFormatter MD_FMT = DateTimeFormatter.ofPattern("MM-dd");

    private ClinicalDateUtil() {
    }

    public static int normalizeCutoffHour(Integer cutoffHour) {
        if (cutoffHour == null) {
            return DEFAULT_CUTOFF_HOUR;
        }
        if (cutoffHour < 0 || cutoffHour > 23) {
            return DEFAULT_CUTOFF_HOUR;
        }
        return cutoffHour;
    }

    /**
     * 将实际记录时间折算为所属临床统计日。
     * 例（cutoffHour=7）：2026-12-01 03:30 归属 2026-11-30；2026-12-01 07:00 归属 2026-12-01。
     */
    public static LocalDate resolveClinicalDate(LocalDateTime recordTime, Integer cutoffHour) {
        int hour = normalizeCutoffHour(cutoffHour);
        LocalDateTime time = recordTime != null ? recordTime : LocalDateTime.now();
        if (hour > 0 && time.getHour() < hour) {
            return time.toLocalDate().minusDays(1);
        }
        return time.toLocalDate();
    }

    public static LocalDate currentClinicalDate(Integer cutoffHour) {
        return resolveClinicalDate(LocalDateTime.now(), cutoffHour);
    }

    public static LocalDateTime periodStart(LocalDate clinicalDate, Integer cutoffHour) {
        int hour = normalizeCutoffHour(cutoffHour);
        return clinicalDate.atTime(hour, 0, 0);
    }

    public static LocalDateTime periodEnd(LocalDate clinicalDate, Integer cutoffHour) {
        int hour = normalizeCutoffHour(cutoffHour);
        return clinicalDate.plusDays(1).atTime(hour, 0, 0);
    }

    public static String formatPeriodLabel(LocalDate clinicalDate, Integer cutoffHour) {
        if (clinicalDate == null) {
            return "";
        }
        int hour = normalizeCutoffHour(cutoffHour);
        if (hour == 0) {
            return clinicalDate.format(MD_FMT) + " 00:00 ~ 23:59";
        }
        String hh = String.format("%02d:00", hour);
        return clinicalDate.format(MD_FMT) + " " + hh + " ~ " + clinicalDate.plusDays(1).format(MD_FMT) + " " + hh;
    }
}
