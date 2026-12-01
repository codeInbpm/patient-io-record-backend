package com.patient.io.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.patient.io.entity.NurseSchedule;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Mapper
public interface NurseScheduleMapper extends BaseMapper<NurseSchedule> {

    List<Map<String, Object>> selectWeekScheduleCells(@Param("wardId") Long wardId,
                                                      @Param("startDate") LocalDate startDate,
                                                      @Param("endDate") LocalDate endDate);

    @InterceptorIgnore(tenantLine = "true")
    int insertIgnoreSchedule(NurseSchedule schedule);

    List<Map<String, Object>> selectDutyRowsForBedSync(@Param("wardId") Long wardId,
                                                       @Param("scheduleDate") LocalDate scheduleDate);

    @InterceptorIgnore(tenantLine = "true")
    int upsertNursePatientRelation(@Param("hospitalId") Long hospitalId,
                                   @Param("nurseId") Long nurseId,
                                   @Param("wardId") Long wardId,
                                   @Param("patientId") Long patientId,
                                   @Param("bedId") Long bedId,
                                   @Param("assignBy") Long assignBy);

    List<Map<String, Object>> selectDutyNurses(@Param("wardId") Long wardId,
                                               @Param("scheduleDate") LocalDate scheduleDate,
                                               @Param("shiftCodes") List<String> shiftCodes);

    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> selectNurseSchedulesInRange(@Param("nurseId") Long nurseId,
                                                          @Param("startDate") LocalDate startDate,
                                                          @Param("endDate") LocalDate endDate);

    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> selectWorkSchedulesForRemind(@Param("startDate") LocalDate startDate,
                                                           @Param("endDate") LocalDate endDate);
}
