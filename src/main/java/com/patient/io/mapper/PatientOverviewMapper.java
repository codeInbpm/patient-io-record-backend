package com.patient.io.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.patient.io.vo.PatientWithWardVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface PatientOverviewMapper {

    /**
     * 查询患者及所属病区基础信息（由 Service 层显式校验跨院 403，故跳过自动租户过滤）
     */
    @InterceptorIgnore(tenantLine = "true")
    PatientWithWardVO selectPatientWithWard(@Param("patientId") Long patientId);

    /**
     * 查询负责该患者的责任护士姓名列表
     */
    List<String> selectResponsibleNurseNames(@Param("patientId") Long patientId);
}
