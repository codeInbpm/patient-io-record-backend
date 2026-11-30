package com.patient.io.mapper;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import com.patient.io.common.TenantContext;
import com.patient.io.config.MybatisPlusConfig;
import com.patient.io.entity.WardBedHandoverNote;
import com.patient.io.vo.CorrectionRequestVO;
import com.patient.io.vo.FeedbackItemVO;
import com.patient.io.vo.PatientWithWardVO;
import com.patient.io.vo.ShiftHandoverVO;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 校验所有已迁移 MyBatis XML 映射文件语法、动态 SQL 解析及多租户拦截器白名单配置
 */
class MyBatisMapperXmlValidationTest {

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private MybatisConfiguration loadXml(String resourcePath) throws Exception {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        ClassPathResource xmlResource = new ClassPathResource(resourcePath);
        assertTrue(xmlResource.exists(), resourcePath + " 必须存在");
        try (InputStream in = xmlResource.getInputStream()) {
            XMLMapperBuilder builder = new XMLMapperBuilder(
                    in, configuration, xmlResource.getPath(), configuration.getSqlFragments());
            builder.parse();
        }
        return configuration;
    }

    @Test
    void recordCorrectionRequestMapperXml_parsesAllDynamicSqlCorrectly() throws Exception {
        MybatisConfiguration cfg = loadXml("mapper/RecordCorrectionRequestMapper.xml");

        // 1. selectPendingList
        MappedStatement pendingStmt = cfg.getMappedStatement(
                RecordCorrectionRequestMapper.class.getName() + ".selectPendingList");
        assertEquals(CorrectionRequestVO.class, pendingStmt.getResultMaps().get(0).getType());

        Map<String, Object> paramsWithFilters = new HashMap<>();
        paramsWithFilters.put("wardId", 36L);
        paramsWithFilters.put("status", "PENDING");
        String sqlWithFilters = pendingStmt.getBoundSql(paramsWithFilters).getSql().replaceAll("\\s+", " ");
        assertTrue(sqlWithFilters.contains("r.status = ?"), sqlWithFilters);
        assertTrue(sqlWithFilters.contains("p.ward_id = ?"), sqlWithFilters);

        Map<String, Object> emptyParams = new HashMap<>();
        emptyParams.put("wardId", null);
        emptyParams.put("status", "");
        assertFalse(pendingStmt.getBoundSql(emptyParams).getSql().toUpperCase().contains("WHERE"));

        // 2. selectRejectedByPatientIds
        MappedStatement rejectedStmt = cfg.getMappedStatement(
                RecordCorrectionRequestMapper.class.getName() + ".selectRejectedByPatientIds");
        Map<String, Object> idsParam = Collections.singletonMap("patientIds", Arrays.asList(101L, 102L));
        String sqlRejected = rejectedStmt.getBoundSql(idsParam).getSql().replaceAll("\\s+", " ");
        assertTrue(sqlRejected.contains("r.patient_id IN ( ? , ? )"), sqlRejected);

        // 3. selectFeedbackPage / countFeedback / selectFeedbackDetail / summary
        MappedStatement fbPage = cfg.getMappedStatement(
                RecordCorrectionRequestMapper.class.getName() + ".selectFeedbackPage");
        assertEquals(FeedbackItemVO.class, fbPage.getResultMaps().get(0).getType());
        Map<String, Object> fbParams = new HashMap<>();
        fbParams.put("hospitalId", 1L);
        fbParams.put("wardId", 36L);
        fbParams.put("category", "CORRECTION");
        fbParams.put("status", "PENDING");
        fbParams.put("keyword", "张三");
        fbParams.put("offset", 0);
        fbParams.put("limit", 20);
        String fbSql = fbPage.getBoundSql(fbParams).getSql().replaceAll("\\s+", " ");
        assertTrue(fbSql.contains("r.category IN ('INTAKE', 'OUTPUT')"), fbSql);
        assertTrue(fbSql.contains("p.hospital_id = ?"), fbSql);
        assertTrue(fbSql.contains("LIMIT ?, ?"), fbSql);

        MappedStatement summaryStmt = cfg.getMappedStatement(
                RecordCorrectionRequestMapper.class.getName() + ".selectPendingSummary");
        Map<String, Object> sumParams = new HashMap<>();
        sumParams.put("hospitalId", 1L);
        sumParams.put("wardId", 36L);
        sumParams.put("symptomDeadline", LocalDateTime.now());
        sumParams.put("familyDeadline", LocalDateTime.now());
        sumParams.put("correctionDeadline", LocalDateTime.now());
        String sumSql = summaryStmt.getBoundSql(sumParams).getSql().replaceAll("\\s+", " ");
        assertTrue(sumSql.contains("r.status = 'PENDING'"), sumSql);
        assertTrue(sumSql.contains("pending_total"), sumSql);
    }

    @Test
    void patientOverviewAndRbacAndHandoverXmls_parseCleanly() throws Exception {
        // PatientOverviewMapper.xml
        MybatisConfiguration poCfg = loadXml("mapper/PatientOverviewMapper.xml");
        MappedStatement pwStmt = poCfg.getMappedStatement(PatientOverviewMapper.class.getName() + ".selectPatientWithWard");
        assertEquals(PatientWithWardVO.class, pwStmt.getResultMaps().get(0).getType());
        assertTrue(pwStmt.getBoundSql(Collections.singletonMap("patientId", 1L)).getSql().contains("LEFT JOIN ward"));

        // RbacQueryMapper.xml
        MybatisConfiguration rbacCfg = loadXml("mapper/RbacQueryMapper.xml");
        MappedStatement acctPage = rbacCfg.getMappedStatement(RbacQueryMapper.class.getName() + ".selectAccountPage");
        Map<String, Object> acctParams = new HashMap<>();
        acctParams.put("hospitalId", 1L);
        acctParams.put("userType", "NURSE");
        acctParams.put("keyword", "张");
        acctParams.put("status", 1);
        acctParams.put("roleCode", "HEAD_NURSE");
        acctParams.put("limit", 20);
        acctParams.put("offset", 0);
        String acctSql = acctPage.getBoundSql(acctParams).getSql().replaceAll("\\s+", " ");
        assertTrue(acctSql.contains("UNION ALL"), acctSql);
        assertTrue(acctSql.contains("LIMIT ? OFFSET ?"), acctSql);

        MappedStatement grantsStmt = rbacCfg.getMappedStatement(RbacQueryMapper.class.getName() + ".selectActiveGrantsForAccounts");
        Map<String, Object> grantParams = new HashMap<>();
        grantParams.put("adminIds", Arrays.asList(1L, 2L));
        grantParams.put("nurseIds", Collections.singletonList(10L));
        String grantSql = grantsStmt.getBoundSql(grantParams).getSql().replaceAll("\\s+", " ");
        assertTrue(grantSql.contains("OR"), grantSql);
        assertTrue(grantSql.contains("ur.user_type = 'ADMIN'"), grantSql);
        assertTrue(grantSql.contains("ur.user_type = 'NURSE'"), grantSql);

        // ShiftHandoverMapper.xml
        MybatisConfiguration shCfg = loadXml("mapper/ShiftHandoverMapper.xml");
        MappedStatement shHist = shCfg.getMappedStatement(ShiftHandoverMapper.class.getName() + ".selectHistoryPage");
        assertEquals(ShiftHandoverVO.class, shHist.getResultMaps().get(0).getType());
        Map<String, Object> shParams = new HashMap<>();
        shParams.put("hospitalId", 1L);
        shParams.put("wardId", 36L);
        shParams.put("status", "SUBMITTED");
        shParams.put("offset", 0);
        shParams.put("limit", 20);
        assertTrue(shHist.getBoundSql(shParams).getSql().contains("h.status = ?"));

        // WardBedHandoverNoteMapper.xml
        MybatisConfiguration noteCfg = loadXml("mapper/WardBedHandoverNoteMapper.xml");
        MappedStatement noteStmt = noteCfg.getMappedStatement(WardBedHandoverNoteMapper.class.getName() + ".selectActiveNotesForSheet");
        assertEquals(WardBedHandoverNote.class, noteStmt.getResultMaps().get(0).getType());
        Map<String, Object> noteParams = new HashMap<>();
        noteParams.put("wardId", 36L);
        noteParams.put("shiftDate", LocalDate.of(2026, 11, 30));
        BoundSql noteBound = noteStmt.getBoundSql(noteParams);
        assertTrue(noteBound.getSql().contains("ward_bed_handover_note"));

        // AlertAckMapper.xml
        MybatisConfiguration alertCfg = loadXml("mapper/AlertAckMapper.xml");
        MappedStatement alertBalance = alertCfg.getMappedStatement(AlertAckMapper.class.getName() + ".selectBalanceAlertRows");
        Map<String, Object> abParams = new HashMap<>();
        abParams.put("sinceDate", LocalDate.of(2026, 11, 29));
        abParams.put("wardId", 36L);
        abParams.put("hospitalId", 1L);
        String abSql = alertBalance.getBoundSql(abParams).getSql().replaceAll("\\s+", " ");
        assertTrue(abSql.contains("ds.ward_id = ?"), abSql);
        assertTrue(abSql.contains("p.hospital_id = ?"), abSql);

        MappedStatement alertNurses = alertCfg.getMappedStatement(AlertAckMapper.class.getName() + ".selectPrimaryNursesByPatientIds");
        String anSql = alertNurses.getBoundSql(Collections.singletonMap("patientIds", Arrays.asList(10L, 20L)))
                .getSql().replaceAll("\\s+", " ");
        assertTrue(anSql.contains("r.patient_id IN ( ? , ? )"), anSql);

        assertNotNull(alertCfg.getMappedStatement(AlertAckMapper.class.getName() + ".upsertNotify"));
        assertNotNull(alertCfg.getMappedStatement(AlertAckMapper.class.getName() + ".upsertAccept"));
        assertNotNull(alertCfg.getMappedStatement(AlertAckMapper.class.getName() + ".upsertResolve"));
        assertNotNull(alertCfg.getMappedStatement(AlertAckMapper.class.getName() + ".upsertClose"));
        assertNotNull(alertCfg.getMappedStatement(AlertAckMapper.class.getName() + ".autoCloseByKey"));

        // NurseScheduleMapper.xml
        MybatisConfiguration schedCfg = loadXml("mapper/NurseScheduleMapper.xml");
        MappedStatement dutyNurses = schedCfg.getMappedStatement(NurseScheduleMapper.class.getName() + ".selectDutyNurses");
        Map<String, Object> dnParams = new HashMap<>();
        dnParams.put("wardId", 36L);
        dnParams.put("scheduleDate", LocalDate.of(2026, 11, 30));
        dnParams.put("shiftCodes", Arrays.asList("DAY_7", "NIGHT"));
        String dnSql = dutyNurses.getBoundSql(dnParams).getSql().replaceAll("\\s+", " ");
        assertTrue(dnSql.contains("s.shift_code IN ( ? , ? )"), dnSql);
        assertNotNull(schedCfg.getMappedStatement(NurseScheduleMapper.class.getName() + ".insertIgnoreSchedule"));
        assertNotNull(schedCfg.getMappedStatement(NurseScheduleMapper.class.getName() + ".upsertNursePatientRelation"));
    }

    @Test
    void tenantInterceptor_ignoresTablesWithoutHospitalId() {
        TenantContext.setHospitalId(1L);

        MybatisPlusConfig config = new MybatisPlusConfig();
        MybatisPlusInterceptor interceptor = config.mybatisPlusInterceptor();

        TenantLineHandler handler = null;
        for (InnerInterceptor inner : interceptor.getInterceptors()) {
            if (inner instanceof TenantLineInnerInterceptor) {
                handler = ((TenantLineInnerInterceptor) inner).getTenantLineHandler();
                break;
            }
        }
        assertNotNull(handler, "必须配置 TenantLineInnerInterceptor");

        assertTrue(handler.ignoreTable("record_delete_log"));
        assertTrue(handler.ignoreTable("record_correction_request"));
        assertTrue(handler.ignoreTable("shift_definition"), "shift_definition 平台默认班次使用 hospital_id=0，必须忽略租户过滤");
        assertFalse(handler.ignoreTable("patient"));
        assertFalse(handler.ignoreTable("shift_handover"));
        assertFalse(handler.ignoreTable("ward_bed_handover_note"));
        assertFalse(handler.ignoreTable("alert_ack"));
        assertFalse(handler.ignoreTable("nurse_schedule"));
    }
}
