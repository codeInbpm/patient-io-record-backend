package com.patient.io.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.patient.io.common.UserContext;
import com.patient.io.entity.RecordCorrectionRequest;
import com.patient.io.mapper.RecordCorrectionRequestMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

/**
 * 验证 FluidRecordServiceImpl 中由 JdbcTemplate 迁移至 MyBatis-Plus 的核对单查询与自动收口逻辑
 */
@ExtendWith(MockitoExtension.class)
class FluidRecordCorrectionMigrationTest {

    @Mock
    private RecordCorrectionRequestMapper recordCorrectionRequestMapper;

    @InjectMocks
    private FluidRecordServiceImpl fluidRecordService;

    @BeforeAll
    static void initLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, RecordCorrectionRequest.class);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    @SuppressWarnings("unchecked")
    void queryCorrectionStatus_returnsLatestStatePerRecordAndCategory() throws Exception {
        RecordCorrectionRequest older = new RecordCorrectionRequest();
        older.setId(1L);
        older.setRecordId(100L);
        older.setCategory("INTAKE");
        older.setStatus("PENDING");

        RecordCorrectionRequest newer = new RecordCorrectionRequest();
        newer.setId(2L);
        newer.setRecordId(100L);
        newer.setCategory("INTAKE");
        newer.setStatus("HANDLED");

        when(recordCorrectionRequestMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(Arrays.asList(older, newer));

        Method method = FluidRecordServiceImpl.class.getDeclaredMethod("queryCorrectionStatus", Collection.class);
        method.setAccessible(true);
        Map<String, ?> result = (Map<String, ?>) method.invoke(fluidRecordService, Collections.singletonList(100L));

        assertEquals(1, result.size());
        assertTrue(result.containsKey("100:INTAKE"));
        verify(recordCorrectionRequestMapper).selectList(any(LambdaQueryWrapper.class));
    }

    @Test
    void closeCorrectionRequests_executesLambdaUpdateWithoutThrowing() throws Exception {
        UserContext.set(new UserContext.CurrentUserInfo(5L, "nurse", "NURSE"));

        Method method = FluidRecordServiceImpl.class.getDeclaredMethod("closeCorrectionRequests", Long.class, String.class);
        method.setAccessible(true);
        method.invoke(fluidRecordService, 100L, "INTAKE");

        verify(recordCorrectionRequestMapper).update(isNull(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void closeCorrectionRequests_skipsWhenRecordIdIsNull() throws Exception {
        Method method = FluidRecordServiceImpl.class.getDeclaredMethod("closeCorrectionRequests", Long.class, String.class);
        method.setAccessible(true);
        method.invoke(fluidRecordService, null, "INTAKE");

        verifyNoInteractions(recordCorrectionRequestMapper);
    }
}
