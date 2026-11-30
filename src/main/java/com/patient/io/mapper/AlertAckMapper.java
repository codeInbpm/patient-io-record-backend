package com.patient.io.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.patient.io.entity.AlertAck;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Mapper
public interface AlertAckMapper extends BaseMapper<AlertAck> {

    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> selectTimeline(@Param("alertKey") String alertKey);

    @InterceptorIgnore(tenantLine = "true")
    int upsertNotify(AlertAck ack);

    @InterceptorIgnore(tenantLine = "true")
    int upsertAccept(AlertAck ack);

    @InterceptorIgnore(tenantLine = "true")
    int upsertResolve(AlertAck ack);

    @InterceptorIgnore(tenantLine = "true")
    int upsertClose(AlertAck ack);

    @InterceptorIgnore(tenantLine = "true")
    int autoCloseByKey(@Param("alertKey") String alertKey, @Param("text") String text);

    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> selectBalanceAlertRows(@Param("sinceDate") LocalDate sinceDate,
                                                     @Param("wardId") Long wardId,
                                                     @Param("hospitalId") Long hospitalId);

    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> selectInfusionAlertRows(@Param("deadline") LocalDateTime deadline,
                                                      @Param("wardId") Long wardId,
                                                      @Param("hospitalId") Long hospitalId);

    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> selectAssignAlertRows(@Param("wardId") Long wardId,
                                                    @Param("hospitalId") Long hospitalId);

    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> selectHandoverAlertRows(@Param("today") LocalDate today,
                                                      @Param("wardId") Long wardId,
                                                      @Param("hospitalId") Long hospitalId);

    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> selectPrimaryNursesByPatientIds(@Param("patientIds") List<Long> patientIds);
}
