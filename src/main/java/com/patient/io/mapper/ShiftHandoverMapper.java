package com.patient.io.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.patient.io.entity.ShiftHandover;
import com.patient.io.vo.ShiftHandoverVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.util.List;

@Mapper
public interface ShiftHandoverMapper extends BaseMapper<ShiftHandover> {

    ShiftHandoverVO selectDetailById(@Param("id") Long id);

    ShiftHandoverVO selectCurrent(@Param("wardId") Long wardId,
                                  @Param("shiftDate") LocalDate shiftDate,
                                  @Param("shiftType") String shiftType);

    @InterceptorIgnore(tenantLine = "true")
    List<ShiftHandoverVO> selectPendingForNurse(@Param("hospitalId") Long hospitalId,
                                                @Param("wardId") Long wardId,
                                                @Param("fromDate") LocalDate fromDate);

    @InterceptorIgnore(tenantLine = "true")
    long countHistory(@Param("hospitalId") Long hospitalId,
                      @Param("wardId") Long wardId,
                      @Param("status") String status);

    @InterceptorIgnore(tenantLine = "true")
    List<ShiftHandoverVO> selectHistoryPage(@Param("hospitalId") Long hospitalId,
                                            @Param("wardId") Long wardId,
                                            @Param("status") String status,
                                            @Param("offset") int offset,
                                            @Param("limit") int limit);
}
