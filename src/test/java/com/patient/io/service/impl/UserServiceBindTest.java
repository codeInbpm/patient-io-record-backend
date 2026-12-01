package com.patient.io.service.impl;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UserServiceBindTest {

    @Test
    void matchesHospitalNo_supportsFullCaseInsensitiveAndLast4Digits() {
        assertTrue(UserServiceImpl.matchesHospitalNo("ZY202611001", "ZY202611001"));
        assertTrue(UserServiceImpl.matchesHospitalNo("ZY202611001", "zy202611001"));
        assertTrue(UserServiceImpl.matchesHospitalNo("ZY202611001", "  1001 "));
        assertTrue(UserServiceImpl.matchesHospitalNo("ZY202611001", "1001"));
    }

    @Test
    void matchesHospitalNo_rejectsShortOrWrongSuffixOrSubstring() {
        assertFalse(UserServiceImpl.matchesHospitalNo("ZY202611001", "001"));
        assertFalse(UserServiceImpl.matchesHospitalNo("ZY202611001", "2026"));
        assertFalse(UserServiceImpl.matchesHospitalNo("ZY202611001", "1002"));
        assertFalse(UserServiceImpl.matchesHospitalNo("ZY202611001", ""));
        assertFalse(UserServiceImpl.matchesHospitalNo(null, "1001"));
    }
}
