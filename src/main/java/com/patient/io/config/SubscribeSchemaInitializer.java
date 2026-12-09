package com.patient.io.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 微信小程序订阅消息配额池表结构幂等初始化
 */
@Slf4j
@Component
@Order(6)
public class SubscribeSchemaInitializer implements ApplicationRunner {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_subscribe_quota'",
                    Integer.class);
            if (count == null || count == 0) {
                jdbcTemplate.execute(
                        "CREATE TABLE IF NOT EXISTS `user_subscribe_quota` (" +
                                "`id` bigint NOT NULL AUTO_INCREMENT," +
                                "`user_id` bigint NOT NULL COMMENT 'sys_user.id'," +
                                "`openid` varchar(128) NOT NULL COMMENT '小程序openid'," +
                                "`template_key` varchar(32) NOT NULL COMMENT 'INFUSION/SCHEDULE/IO_RECORD'," +
                                "`template_id` varchar(128) NOT NULL COMMENT '微信模板ID'," +
                                "`remain_count` int NOT NULL DEFAULT '0' COMMENT '剩余可下发额度'," +
                                "`always_accept` tinyint NOT NULL DEFAULT '0' COMMENT '是否已勾选总是保持以上选择(1=是,0=否)'," +
                                "`remind_enabled` tinyint NOT NULL DEFAULT '1' COMMENT '用户是否开启该类提醒(1=开,0=关)'," +
                                "`last_replenish_time` datetime DEFAULT NULL COMMENT '最近蓄水时间'," +
                                "`last_send_time` datetime DEFAULT NULL COMMENT '最近下发时间'," +
                                "`create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP," +
                                "`update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP," +
                                "PRIMARY KEY (`id`)," +
                                "UNIQUE KEY `uk_user_tpl` (`user_id`,`template_id`)," +
                                "KEY `idx_key_remain` (`template_key`,`remain_count`,`remind_enabled`)" +
                                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='小程序订阅消息静默蓄水配额池'"
                );
                log.info("已自动创建表 user_subscribe_quota");
            }
        } catch (Exception e) {
            log.warn("订阅配额表结构自检跳过: {}", e.getMessage());
        }
    }
}
