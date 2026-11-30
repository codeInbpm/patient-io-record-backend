package com.patient.io.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.patient.io.entity.RecordCorrectionRequest;
import com.patient.io.vo.CorrectionRequestVO;
import com.patient.io.vo.FeedbackItemVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Mapper
public interface RecordCorrectionRequestMapper extends BaseMapper<RecordCorrectionRequest> {

    /**
     * 护士端待核对列表（关联患者姓名与床号）
     */
    List<CorrectionRequestVO> selectPendingList(@Param("wardId") Long wardId,
                                                @Param("status") String status);

    /**
     * 患者端被退回待重记列表（关联患者姓名与床号）
     */
    List<CorrectionRequestVO> selectRejectedByPatientIds(@Param("patientIds") List<Long> patientIds);

    /**
     * 反馈中心分页总数
     */
    @InterceptorIgnore(tenantLine = "true")
    long countFeedback(@Param("hospitalId") Long hospitalId,
                       @Param("wardId") Long wardId,
                       @Param("category") String category,
                       @Param("status") String status,
                       @Param("keyword") String keyword);

    /**
     * 反馈中心分页列表
     */
    @InterceptorIgnore(tenantLine = "true")
    List<FeedbackItemVO> selectFeedbackPage(@Param("hospitalId") Long hospitalId,
                                            @Param("wardId") Long wardId,
                                            @Param("category") String category,
                                            @Param("status") String status,
                                            @Param("keyword") String keyword,
                                            @Param("offset") int offset,
                                            @Param("limit") int limit);

    /**
     * 反馈中心详情
     */
    @InterceptorIgnore(tenantLine = "true")
    FeedbackItemVO selectFeedbackDetail(@Param("id") Long id);

    /**
     * 反馈中心待处理 KPI 统计
     */
    @InterceptorIgnore(tenantLine = "true")
    Map<String, Object> selectPendingSummary(@Param("hospitalId") Long hospitalId,
                                             @Param("wardId") Long wardId,
                                             @Param("symptomDeadline") LocalDateTime symptomDeadline,
                                             @Param("familyDeadline") LocalDateTime familyDeadline,
                                             @Param("correctionDeadline") LocalDateTime correctionDeadline);

    /**
     * 反馈中心今日已处理 KPI 统计
     */
    @InterceptorIgnore(tenantLine = "true")
    Map<String, Object> selectHandledTodaySummary(@Param("hospitalId") Long hospitalId,
                                                  @Param("wardId") Long wardId,
                                                  @Param("todayStart") LocalDateTime todayStart);

    /**
     * 历史反馈补齐病区冗余
     */
    @InterceptorIgnore(tenantLine = "true")
    int backfillWard();
}
