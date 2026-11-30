package com.patient.io.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.patient.io.entity.WardBedHandoverNote;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.util.List;

@Mapper
public interface WardBedHandoverNoteMapper extends BaseMapper<WardBedHandoverNote> {

    /**
     * 查询某病区某日活页交班本生效中的全部逐床记录（BASE 全部生效 + TODO 未完成或当日已完成 + RED 当日生效）
     */
    List<WardBedHandoverNote> selectActiveNotesForSheet(@Param("wardId") Long wardId,
                                                        @Param("shiftDate") LocalDate shiftDate);
}
