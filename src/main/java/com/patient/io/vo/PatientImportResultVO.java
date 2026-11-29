package com.patient.io.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * 病患批量导入结果返回对象
 */
@Data
public class PatientImportResultVO {
    /** 有效数据总行数（不含表头、说明行、示例行与空行） */
    private int totalCount;
    /** 成功导入条数 */
    private int successCount;
    /** 导入失败条数 */
    private int failCount;
    /** 自动跳过的说明/示例行数 */
    private int skippedCount;
    /** 失败明细 */
    private List<RowError> errors = new ArrayList<>();

    public void addError(int rowNum, String hospitalNo, String patientName, String reason) {
        this.errors.add(new RowError(rowNum, hospitalNo, patientName, reason));
        this.failCount = this.errors.size();
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RowError {
        /** Excel 原始行号（从 1 开始） */
        private int rowNum;
        /** 住院号 */
        private String hospitalNo;
        /** 病患姓名 */
        private String patientName;
        /** 失败原因 */
        private String reason;
    }
}
