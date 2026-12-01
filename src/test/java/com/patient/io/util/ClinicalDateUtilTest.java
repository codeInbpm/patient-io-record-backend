package com.patient.io.util;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClinicalDateUtilTest {

    @Test
    void resolveClinicalDate_7to7Cutoff_assignsEarlyMorningToPreviousDay() {
        LocalDateTime at3Am = LocalDateTime.of(2026, 12, 1, 3, 30);
        assertEquals(LocalDate.of(2026, 11, 30), ClinicalDateUtil.resolveClinicalDate(at3Am, 7));

        LocalDateTime at659 = LocalDateTime.of(2026, 12, 1, 6, 59);
        assertEquals(LocalDate.of(2026, 11, 30), ClinicalDateUtil.resolveClinicalDate(at659, 7));

        LocalDateTime at700 = LocalDateTime.of(2026, 12, 1, 7, 0);
        assertEquals(LocalDate.of(2026, 12, 1), ClinicalDateUtil.resolveClinicalDate(at700, 7));
    }

    @Test
    void resolveClinicalDate_zeroCutoff_keepsNaturalDay() {
        LocalDateTime at2Am = LocalDateTime.of(2026, 12, 1, 2, 15);
        assertEquals(LocalDate.of(2026, 12, 1), ClinicalDateUtil.resolveClinicalDate(at2Am, 0));
    }

    @Test
    void formatPeriodLabel_formatsBoth7to7AndNaturalDay() {
        assertEquals("11-30 07:00 ~ 12-01 07:00",
                ClinicalDateUtil.formatPeriodLabel(LocalDate.of(2026, 11, 30), 7));
        assertEquals("11-30 00:00 ~ 23:59",
                ClinicalDateUtil.formatPeriodLabel(LocalDate.of(2026, 11, 30), 0));
    }
}
