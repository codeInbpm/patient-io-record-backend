package com.patient.io.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 交班闭环与补液巡视字段幂等自检，防止数据库未手工执行增量 DDL 导致 Unknown column。
 */
@Slf4j
@Component
@Order(5)
public class HandoverSchemaInitializer implements ApplicationRunner {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            ensureShiftHandoverColumns();
            ensureSpecialHandoverSignatureColumn();
            ensureInfusionPatrolTable();
            ensureScheduleRemindLogTable();
        } catch (Exception e) {
            log.warn("交班/巡视表结构自检跳过: {}", e.getMessage());
        }
    }

    private void ensureShiftHandoverColumns() {
        List<String> existing = jdbcTemplate.queryForList(
                "SELECT COLUMN_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'shift_handover'",
                String.class);
        if (existing.isEmpty()) {
            return;
        }
        Map<String, String> cols = new LinkedHashMap<>();
        cols.put("target_receiver_ids", "varchar(255) DEFAULT NULL COMMENT '指定的下一班接班护士ID列表(逗号分隔)'");
        cols.put("target_receiver_names", "varchar(255) DEFAULT NULL COMMENT '指定的下一班接班护士姓名快照'");
        cols.put("handover_bed_count", "int NOT NULL DEFAULT '0' COMMENT '自动移交床位数'");
        cols.put("handover_bed_nos", "varchar(500) DEFAULT NULL COMMENT '自动移交床号快照'");
        for (Map.Entry<String, String> entry : cols.entrySet()) {
            if (!existing.contains(entry.getKey())) {
                jdbcTemplate.execute("ALTER TABLE `shift_handover` ADD COLUMN `" + entry.getKey() + "` " + entry.getValue());
                log.info("已为 shift_handover 补齐列 {}", entry.getKey());
            }
        }
        // 解除旧版 (ward_id, shift_date, shift_type) 唯一索引：同病区同班次允许多个责任组/多位护士各自独立提交交班
        Integer ukExists = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'shift_handover' AND INDEX_NAME = 'uk_ward_date_shift' AND NON_UNIQUE = 0",
                Integer.class);
        if (ukExists != null && ukExists > 0) {
            jdbcTemplate.execute("ALTER TABLE `shift_handover` DROP INDEX `uk_ward_date_shift`, ADD INDEX `idx_ward_date_shift` (`ward_id`,`shift_date`,`shift_type`)");
            log.info("已将 shift_handover 的 uk_ward_date_shift 转为普通索引，支持同班次多护士独立交班");
        }
    }

    private void ensureSpecialHandoverSignatureColumn() {
        List<String> existing = jdbcTemplate.queryForList(
                "SELECT COLUMN_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'shift_handover_special'",
                String.class);
        if (!existing.isEmpty() && !existing.contains("successor_signature_url")) {
            jdbcTemplate.execute("ALTER TABLE `shift_handover_special` ADD COLUMN `successor_signature_url` varchar(500) DEFAULT NULL COMMENT '接班护士手写电子签名图片地址'");
            log.info("已为 shift_handover_special 补齐列 successor_signature_url");
        }
    }

    private void ensureInfusionPatrolTable() {
        Integer c = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'infusion_patrol'",
                Integer.class);
        if (c == null || c == 0) {
            jdbcTemplate.execute(
                    "CREATE TABLE IF NOT EXISTS `infusion_patrol` (" +
                            "`id` bigint NOT NULL AUTO_INCREMENT," +
                            "`hospital_id` bigint NOT NULL DEFAULT '1'," +
                            "`ward_id` bigint DEFAULT NULL," +
                            "`infusion_id` bigint NOT NULL," +
                            "`patient_id` bigint DEFAULT NULL," +
                            "`bed_no` varchar(32) DEFAULT NULL," +
                            "`patient_name` varchar(64) DEFAULT NULL," +
                            "`drip_rate` int DEFAULT NULL COMMENT '当前滴速(滴/分)'," +
                            "`remaining_ml` int DEFAULT NULL COMMENT '估算剩余量(ml)'," +
                            "`status` varchar(16) NOT NULL DEFAULT 'NORMAL' COMMENT 'NORMAL/ABNORMAL'," +
                            "`abnormal_reason` varchar(255) DEFAULT NULL," +
                            "`remark` varchar(500) DEFAULT NULL," +
                            "`nurse_id` bigint DEFAULT NULL," +
                            "`nurse_name` varchar(64) DEFAULT NULL," +
                            "`patrol_time` datetime NOT NULL," +
                            "`create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP," +
                            "PRIMARY KEY (`id`)," +
                            "KEY `idx_infusion_time` (`infusion_id`,`patrol_time`)," +
                            "KEY `idx_ward_time` (`ward_id`,`patrol_time`)" +
                            ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='补液巡视打卡记录'"
            );
            log.info("已创建表 infusion_patrol");
        }
    }

    private void ensureScheduleRemindLogTable() {
        Integer c = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'nurse_schedule_remind_log'",
                Integer.class);
        if (c == null || c == 0) {
            jdbcTemplate.execute(
                    "CREATE TABLE IF NOT EXISTS `nurse_schedule_remind_log` (" +
                            "`id` bigint NOT NULL AUTO_INCREMENT," +
                            "`schedule_id` bigint DEFAULT NULL COMMENT '排班记录ID'," +
                            "`hospital_id` bigint NOT NULL DEFAULT '1'," +
                            "`ward_id` bigint DEFAULT NULL," +
                            "`nurse_id` bigint NOT NULL," +
                            "`schedule_date` date NOT NULL," +
                            "`shift_code` varchar(32) NOT NULL," +
                            "`shift_start_time` datetime NOT NULL," +
                            "`remind_time` datetime NOT NULL," +
                            "`sent_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP," +
                            "`status` tinyint NOT NULL DEFAULT '1' COMMENT '1-发送成功, 0-发送失败'," +
                            "`remark` varchar(255) DEFAULT NULL," +
                            "PRIMARY KEY (`id`)," +
                            "UNIQUE KEY `uk_nurse_date_shift` (`nurse_id`, `schedule_date`, `shift_code`)," +
                            "KEY `idx_date` (`schedule_date`)" +
                            ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='护士排班上班前微信提醒防重日志'"
            );
            log.info("已创建表 nurse_schedule_remind_log");
        }
    }
}
