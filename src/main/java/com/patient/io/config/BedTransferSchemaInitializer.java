package com.patient.io.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 调床/转科申请及记录床号快照幂等自检。
 */
@Slf4j
@Component
@Order(6)
public class BedTransferSchemaInitializer implements ApplicationRunner {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        ensureColumn("bed", "enabled", "tinyint NOT NULL DEFAULT 1 COMMENT '是否启用：1-启用, 0-停用'");
        ensureColumn("intake_record", "bed_no", "varchar(32) DEFAULT NULL COMMENT '记录时床号快照（审计用）'");
        ensureColumn("output_record", "bed_no", "varchar(32) DEFAULT NULL COMMENT '记录时床号快照（审计用）'");
        ensureColumn("patient", "source_ward_id", "bigint DEFAULT NULL COMMENT '转入来源病区ID'");
        ensureColumn("patient", "source_ward_name", "varchar(64) DEFAULT NULL COMMENT '转入来源科室/病区名称'");
        ensureBedTransferRecordTable();
        ensureColumn("bed_transfer_record", "confirm_nurse_id", "bigint DEFAULT NULL COMMENT '待确认目标床位责任护士ID'");
        ensureColumn("bed_transfer_record", "confirm_nurse_name", "varchar(64) DEFAULT NULL COMMENT '待确认目标床位责任护士姓名'");
        ensureColumn("bed_transfer_record", "displaced_patient_id", "bigint DEFAULT NULL COMMENT '腾床移走的原在床患者ID'");
        ensureColumn("bed_transfer_record", "displaced_to_bed_id", "bigint DEFAULT NULL COMMENT '腾床移走后的新床位ID'");
        ensureColumn("bed_transfer_record", "displaced_to_bed_no", "varchar(32) DEFAULT NULL COMMENT '腾床移走后的新床号'");
        ensurePatientDischargeLogTable();
        ensureColumn("infusion_patrol", "drip_unit", "varchar(16) NOT NULL DEFAULT 'DROP_MIN' COMMENT '速度单位：DROP_MIN=滴/分, ML_H=ml/h'");
    }

    private void ensureColumn(String tableName, String columnName, String columnDef) {
        try {
            List<String> existing = jdbcTemplate.queryForList(
                    "SELECT LOWER(COLUMN_NAME) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?",
                    String.class,
                    tableName);
            if (!existing.isEmpty() && !existing.contains(columnName.toLowerCase())) {
                jdbcTemplate.execute("ALTER TABLE `" + tableName + "` ADD COLUMN `" + columnName + "` " + columnDef);
                log.info("已为 {} 补齐列 {}", tableName, columnName);
            }
        } catch (Exception e) {
            log.warn("检查/补齐 {}.{} 失败: {}", tableName, columnName, e.getMessage());
        }
    }

    private void ensureBedTransferRecordTable() {
        jdbcTemplate.execute(
                "CREATE TABLE IF NOT EXISTS `bed_transfer_record` (" +
                        "`id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID'," +
                        "`hospital_id` bigint DEFAULT NULL COMMENT '医院ID（多租户）'," +
                        "`patient_id` bigint NOT NULL COMMENT '患者ID'," +
                        "`patient_name` varchar(64) DEFAULT NULL COMMENT '患者姓名快照'," +
                        "`hospital_no` varchar(64) DEFAULT NULL COMMENT '住院号快照'," +
                        "`from_ward_id` bigint NOT NULL COMMENT '原病区ID'," +
                        "`from_ward_name` varchar(64) DEFAULT NULL COMMENT '原病区名称快照'," +
                        "`from_bed_id` bigint DEFAULT NULL COMMENT '原床位ID'," +
                        "`from_bed_no` varchar(32) DEFAULT NULL COMMENT '原床号快照'," +
                        "`to_ward_id` bigint NOT NULL COMMENT '目标病区ID'," +
                        "`to_ward_name` varchar(64) DEFAULT NULL COMMENT '目标病区名称快照'," +
                        "`to_bed_id` bigint NOT NULL COMMENT '目标床位ID'," +
                        "`to_bed_no` varchar(32) NOT NULL COMMENT '目标床号快照'," +
                        "`transfer_scope` varchar(20) NOT NULL DEFAULT 'SAME_WARD' COMMENT 'SAME_WARD=同病区调床, CROSS_WARD=跨病区转科'," +
                        "`reason_code` varchar(32) NOT NULL COMMENT '调床原因编码'," +
                        "`reason_text` varchar(255) NOT NULL COMMENT '调床原因说明'," +
                        "`effective_time` datetime NOT NULL COMMENT '期望生效时间'," +
                        "`status` varchar(20) NOT NULL DEFAULT 'APPLIED' COMMENT 'APPLIED=已生效, PENDING=待生效, FAILED=生效失败, CANCELLED=已取消'," +
                        "`operator_id` bigint DEFAULT NULL COMMENT '操作人ID'," +
                        "`operator_type` varchar(20) DEFAULT NULL COMMENT '操作人类型'," +
                        "`operator_name` varchar(64) DEFAULT NULL COMMENT '操作人姓名快照'," +
                        "`operator_role` varchar(32) DEFAULT NULL COMMENT '操作人角色编码'," +
                        "`applied_time` datetime DEFAULT NULL COMMENT '实际生效时间'," +
                        "`fail_reason` varchar(255) DEFAULT NULL COMMENT '生效失败原因'," +
                        "`create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间'," +
                        "`update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间'," +
                        "PRIMARY KEY (`id`)," +
                        "KEY `idx_patient_create` (`patient_id`, `create_time`)," +
                        "KEY `idx_pending_effective` (`status`, `effective_time`)," +
                        "KEY `idx_target_bed_status` (`to_bed_id`, `status`)" +
                        ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='调床/转科申请记录与预约生效队列表'"
        );
    }

    private void ensurePatientDischargeLogTable() {
        jdbcTemplate.execute(
                "CREATE TABLE IF NOT EXISTS `patient_discharge_log` (" +
                        "`id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID'," +
                        "`hospital_id` bigint DEFAULT NULL COMMENT '医院ID'," +
                        "`patient_id` bigint NOT NULL COMMENT '患者ID'," +
                        "`patient_name` varchar(64) NOT NULL COMMENT '患者姓名'," +
                        "`hospital_no` varchar(64) NOT NULL COMMENT '住院号'," +
                        "`gender` tinyint DEFAULT NULL COMMENT '性别：1-男, 2-女'," +
                        "`age` int DEFAULT NULL COMMENT '年龄'," +
                        "`ward_id` bigint NOT NULL COMMENT '原病区ID'," +
                        "`ward_name` varchar(64) DEFAULT NULL COMMENT '原病区名称'," +
                        "`bed_no` varchar(32) DEFAULT NULL COMMENT '原床号'," +
                        "`diagnosis` varchar(255) DEFAULT NULL COMMENT '临床诊断'," +
                        "`admission_type` varchar(32) DEFAULT NULL COMMENT '入院方式'," +
                        "`source_ward_name` varchar(64) DEFAULT NULL COMMENT '原转入来源科室'," +
                        "`discharge_type` varchar(32) NOT NULL DEFAULT 'DISCHARGED' COMMENT 'DISCHARGED=办理出院, TRANSFERRED_OUT=跨病区转出'," +
                        "`to_ward_id` bigint DEFAULT NULL COMMENT '转往病区ID'," +
                        "`to_ward_name` varchar(64) DEFAULT NULL COMMENT '转往病区名称'," +
                        "`to_bed_no` varchar(32) DEFAULT NULL COMMENT '转往床号'," +
                        "`duty_nurse_id` bigint DEFAULT NULL COMMENT '原责任护士ID'," +
                        "`duty_nurse_name` varchar(64) DEFAULT NULL COMMENT '原责任护士姓名'," +
                        "`operator_name` varchar(64) DEFAULT NULL COMMENT '操作人姓名'," +
                        "`discharge_time` datetime NOT NULL COMMENT '出区/出院或转出时间'," +
                        "`create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间'," +
                        "PRIMARY KEY (`id`)," +
                        "KEY `idx_ward_time` (`ward_id`, `discharge_time`)," +
                        "KEY `idx_duty_nurse_time` (`duty_nurse_id`, `discharge_time`)" +
                        ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='出区/出院与跨病区转出归档表'"
        );
    }
}
