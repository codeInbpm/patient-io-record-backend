package com.patient.io.dto;

import lombok.Data;

import java.util.List;
import java.util.Map;

@Data
public class SubscribeReportDTO {
    /**
     * wx.requestSubscribeMessage 返回的结果：{ templateId: 'accept' | 'reject' | 'ban' }
     */
    private Map<String, String> results;

    /**
     * wx.getSetting itemSettings 中确认处于 'accept' 状态的模板ID列表（勾选了总是保持）
     */
    private List<String> alwaysAcceptTemplates;
}
