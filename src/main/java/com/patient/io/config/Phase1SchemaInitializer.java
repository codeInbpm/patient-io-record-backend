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
 * 第一阶段（护士端）增量字段幂等自检：
 * - intake_record / output_record 增加 client_request_id 与唯一索引（弱网离线幂等防重）
 * - ward 增加 io_cutoff_hour（默认 7，支持 7-7 制 24h 统计口径）
 */
@Slf4j
@Component
@Order(6)
public class Phase1SchemaInitializer implements ApplicationRunner {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            ensureClientRequestId("intake_record", "uk_intake_client_req");
            ensureClientRequestId("output_record", "uk_output_client_req");
            ensureWardCutoffHour();
            ensureHeadNurseManagePerm();
        } catch (Exception e) {
            log.warn("第一阶段表结构自检跳过: {}", e.getMessage());
        }
    }

    /**
     * T3-01: 幂等为内置护士长角色(HEAD_NURSE)补授本病区 nurse:manage 权限，消除 PC 端与小程序端权限倒挂
     */
    private void ensureHeadNurseManagePerm() {
        Integer roleTable = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_role_permission'",
                Integer.class);
        if (roleTable == null || roleTable == 0) {
            return;
        }
        int inserted = jdbcTemplate.update(
                "INSERT IGNORE INTO `sys_role_permission` (`role_id`, `permission_id`) " +
                        "SELECT r.`id`, p.`id` FROM `sys_role` r, `sys_permission` p " +
                        "WHERE r.`role_code` = 'HEAD_NURSE' AND p.`perm_code` = 'nurse:manage'");
        if (inserted > 0) {
            log.info("已为 HEAD_NURSE 角色补授 nurse:manage 权限（{} 条）", inserted);
        }
    }

    private void ensureClientRequestId(String tableName, String indexName) {
        List<String> existing = jdbcTemplate.queryForList(
                "SELECT COLUMN_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?",
                String.class, tableName);
        if (existing.isEmpty()) {
            return;
        }
        if (!existing.contains("client_request_id")) {
            jdbcTemplate.execute("ALTER TABLE `" + tableName + "` ADD COLUMN `client_request_id` varchar(64) DEFAULT NULL COMMENT '前端幂等请求ID（弱网/离线补传防重）'");
            log.info("已为 {} 补齐列 client_request_id", tableName);
        }
        Integer idxCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND INDEX_NAME = ?",
                Integer.class, tableName, indexName);
        if (idxCount == null || idxCount == 0) {
            jdbcTemplate.execute("ALTER TABLE `" + tableName + "` ADD UNIQUE KEY `" + indexName + "` (`client_request_id`)");
            log.info("已为 {} 补齐唯一索引 {}", tableName, indexName);
        }
    }

    private void ensureWardCutoffHour() {
        List<String> existing = jdbcTemplate.queryForList(
                "SELECT COLUMN_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'ward'",
                String.class);
        if (!existing.isEmpty() && !existing.contains("io_cutoff_hour")) {
            jdbcTemplate.execute("ALTER TABLE `ward` ADD COLUMN `io_cutoff_hour` tinyint NOT NULL DEFAULT 7 COMMENT '24小时出入量日结时间点(0/7/8)'");
            log.info("已为 ward 补齐列 io_cutoff_hour（默认 7，即 07:00~次日07:00）");
        }
    }
}
