package com.patient.io.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.patient.io.common.TenantContext;
import com.patient.io.common.UserContext;
import com.patient.io.entity.AlertAck;
import com.patient.io.entity.AlertActionLog;
import com.patient.io.entity.Nurse;
import com.patient.io.mapper.AlertAckMapper;
import com.patient.io.mapper.AlertActionLogMapper;
import com.patient.io.mapper.NurseMapper;
import com.patient.io.mapper.PatientMapper;
import com.patient.io.mapper.SysAdminUserMapper;
import com.patient.io.vo.AlertItemVO;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AlertCenterServiceTest {

    @Mock private AlertAckMapper alertAckMapper;
    @Mock private AlertActionLogMapper alertActionLogMapper;
    @Mock private NurseMapper nurseMapper;
    @Mock private PatientMapper patientMapper;
    @Mock private SysAdminUserMapper adminUserMapper;
    @Mock private WechatNoticeService wechatNoticeService;

    @InjectMocks
    private AlertCenterService service;

    @BeforeAll
    static void initLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, AlertAck.class);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
        TenantContext.clear();
    }

    @Test
    @SuppressWarnings("unchecked")
    void list_buildsAlertsAppliesAckStateAndFillsPrimaryNurse() {
        TenantContext.setHospitalId(1L);

        Map<String, Object> balanceRow = new LinkedHashMap<>();
        balanceRow.put("patient_id", 100L);
        balanceRow.put("ward_id", 36L);
        balanceRow.put("record_date", LocalDate.of(2026, 11, 30));
        balanceRow.put("net_balance", new BigDecimal("-1200"));
        balanceRow.put("urine_output", new BigDecimal("300"));
        balanceRow.put("total_intake", new BigDecimal("800"));
        balanceRow.put("total_output", new BigDecimal("2000"));
        balanceRow.put("update_time", LocalDateTime.now().minusMinutes(20));
        balanceRow.put("patient_name", "张三");
        balanceRow.put("bed_no", "01床");
        balanceRow.put("ward_name", "消化内科三病区");

        when(alertAckMapper.selectBalanceAlertRows(any(), eq(36L), eq(1L)))
                .thenReturn(Collections.singletonList(balanceRow));
        when(alertAckMapper.selectInfusionAlertRows(any(), eq(36L), eq(1L))).thenReturn(Collections.emptyList());
        when(alertAckMapper.selectAssignAlertRows(eq(36L), eq(1L))).thenReturn(Collections.emptyList());
        lenient().when(alertAckMapper.selectHandoverAlertRows(any(), eq(36L), eq(1L))).thenReturn(Collections.emptyList());

        AlertAck ack = new AlertAck();
        ack.setAlertKey("BALANCE:100:2026-11-30");
        ack.setStatus("NOTIFIED");
        ack.setAssigneeId(5L);
        ack.setAssigneeName("李护士");
        when(alertAckMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.singletonList(ack));
        when(alertAckMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(2L);

        Map<String, Object> primaryNurse = new LinkedHashMap<>();
        primaryNurse.put("patient_id", 100L);
        primaryNurse.put("id", 5L);
        primaryNurse.put("real_name", "李护士");
        when(alertAckMapper.selectPrimaryNursesByPatientIds(Collections.singletonList(100L)))
                .thenReturn(Collections.singletonList(primaryNurse));

        Map<String, Object> res = service.list(36L, "BALANCE", null);
        List<AlertItemVO> items = (List<AlertItemVO>) res.get("items");
        assertEquals(1, items.size());
        assertEquals("HIGH", items.get(0).getLevel());
        assertEquals("NOTIFIED", items.get(0).getStatus());
        assertEquals("李护士", items.get(0).getPrimaryNurseName());
    }

    @Test
    void autoCloseExpired_closesResolvedExpiredRowsAndWritesLog() {
        AlertAck expired = new AlertAck();
        expired.setAlertKey("INFUSION:99");
        expired.setAlertType("INFUSION");
        when(alertAckMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.singletonList(expired));
        when(alertAckMapper.autoCloseByKey(eq("INFUSION:99"), anyString())).thenReturn(1);

        int closed = service.autoCloseExpired();
        assertEquals(1, closed);
        verify(alertActionLogMapper).insert(any(AlertActionLog.class));
    }

    @Test
    void close_forceClosesEvenWhenAlertNotCurrentlyActive() {
        UserContext.set(new UserContext.CurrentUserInfo(1L, "hn", "HEAD_NURSE"));
        TenantContext.setHospitalId(1L);

        when(alertAckMapper.selectBalanceAlertRows(any(), isNull(), eq(1L))).thenReturn(Collections.emptyList());
        when(alertAckMapper.selectInfusionAlertRows(any(), isNull(), eq(1L))).thenReturn(Collections.emptyList());
        when(alertAckMapper.selectAssignAlertRows(isNull(), eq(1L))).thenReturn(Collections.emptyList());
        lenient().when(alertAckMapper.selectHandoverAlertRows(any(), isNull(), eq(1L))).thenReturn(Collections.emptyList());
        when(alertAckMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.emptyList());
        when(alertAckMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);

        Nurse hn = new Nurse();
        hn.setRealName("张洁护士长");
        when(nurseMapper.selectById(1L)).thenReturn(hn);

        service.close("INFUSION:123", "已床旁拔针");

        verify(alertAckMapper).upsertClose(any(AlertAck.class));
        verify(alertActionLogMapper).insert(any(AlertActionLog.class));
    }

    @Test
    void timeline_delegatesToXmlMapper() {
        Map<String, Object> logRow = Collections.singletonMap("action", "NOTIFY");
        when(alertAckMapper.selectTimeline("INFUSION:1")).thenReturn(Collections.singletonList(logRow));

        List<Map<String, Object>> timeline = service.timeline("INFUSION:1");
        assertEquals(1, timeline.size());
        assertEquals("NOTIFY", timeline.get(0).get("action"));
    }
}
