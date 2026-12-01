package com.patient.io.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * RBAC 增量表幂等自检：自动补齐医院级内置角色权限覆盖表，避免未手工执行 SQL 时报错。
 */
@Slf4j
@Component
@Order(6)
public class RbacSchemaInitializer implements ApplicationRunner {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute(
                    "CREATE TABLE IF NOT EXISTS `sys_hospital_role_permission` ("
                            + "`id` bigint NOT NULL AUTO_INCREMENT,"
                            + "`hospital_id` bigint NOT NULL COMMENT '所属医院ID（>0）',"
                            + "`role_id` bigint NOT NULL COMMENT '平台内置角色ID',"
                            + "`perm_code` varchar(64) NOT NULL COMMENT '权限码，清空权限时用 __EMPTY__ 占位',"
                            + "PRIMARY KEY (`id`),"
                            + "UNIQUE KEY `uk_hosp_role_perm` (`hospital_id`,`role_id`,`perm_code`),"
                            + "KEY `idx_hosp_role` (`hospital_id`,`role_id`)"
                            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='医院级内置角色权限覆盖表'"
            );
        } catch (Exception e) {
            log.warn("RBAC 增量表结构自检跳过: {}", e.getMessage());
        }
    }
}
