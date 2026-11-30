-- 告警闭环改造：通知责任护士 / 接单 / 上报处理 / 复核关闭 / 超时自动关闭
-- 应用启动时会由 P0SchemaInitializer 自动补齐，本文件供 DBA 评审或手工执行。
-- 注意：ADD COLUMN 不支持 IF NOT EXISTS，重复执行会报 Duplicate column，属正常现象。
-- 执行前建议备份：CREATE TABLE alert_ack_bak_20261129 AS SELECT * FROM alert_ack;

ALTER TABLE `alert_ack`
  ADD COLUMN `assignee_id` bigint DEFAULT NULL COMMENT '责任护士ID',
  ADD COLUMN `assignee_name` varchar(64) DEFAULT NULL COMMENT '责任护士姓名快照',
  ADD COLUMN `notified_at` datetime DEFAULT NULL COMMENT '通知时间',
  ADD COLUMN `notify_count` int NOT NULL DEFAULT '0' COMMENT '催办次数',
  ADD COLUMN `accept_time` datetime DEFAULT NULL COMMENT '责任护士接单时间',
  ADD COLUMN `resolve_time` datetime DEFAULT NULL COMMENT '护士上报已处理时间',
  ADD COLUMN `auto_close_at` datetime DEFAULT NULL COMMENT '自动关闭截止时间',
  ADD COLUMN `close_mode` varchar(16) DEFAULT NULL COMMENT 'REVIEW手动复核/AUTO自动关闭/FORCE强制关闭',
  ADD COLUMN `close_reason` varchar(32) DEFAULT NULL COMMENT '关闭原因枚举',
  ADD COLUMN `close_note` varchar(500) DEFAULT NULL COMMENT '关闭说明',
  ADD COLUMN `close_measures` varchar(200) DEFAULT NULL COMMENT '处置措施,逗号分隔',
  ADD COLUMN `bedside_verified` tinyint DEFAULT NULL COMMENT '是否床旁核实 1/0',
  ADD COLUMN `closer_id` bigint DEFAULT NULL COMMENT '实际关闭人ID',
  ADD COLUMN `closer_name` varchar(64) DEFAULT NULL COMMENT '实际关闭人姓名',
  ADD COLUMN `closer_role` varchar(32) DEFAULT NULL COMMENT '关闭人角色',
  ADD COLUMN `snapshot` mediumtext COMMENT '告警快照JSON,业务数据恢复后仍可追溯';

-- 状态扩展：OPEN 待通知 / NOTIFIED 已通知 / ACKED 处置中 / RESOLVED 待复核 / CLOSED 已关闭
ALTER TABLE `alert_ack` MODIFY COLUMN `status` varchar(16) NOT NULL DEFAULT 'OPEN'
  COMMENT 'OPEN待通知, NOTIFIED已通知, ACKED处置中, RESOLVED待复核, CLOSED已关闭';

CREATE TABLE IF NOT EXISTS `alert_action_log` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `hospital_id` bigint NOT NULL DEFAULT '1',
  `alert_key` varchar(128) NOT NULL,
  `alert_type` varchar(32) DEFAULT NULL,
  `action` varchar(32) NOT NULL COMMENT 'NOTIFY/REMIND/ACCEPT/RESOLVE/REVIEW_CLOSE/AUTO_CLOSE/FORCE_CLOSE/REOPEN',
  `from_status` varchar(16) DEFAULT NULL,
  `to_status` varchar(16) DEFAULT NULL,
  `operator_id` bigint DEFAULT NULL,
  `operator_name` varchar(64) DEFAULT NULL,
  `operator_role` varchar(32) DEFAULT NULL,
  `target_name` varchar(64) DEFAULT NULL COMMENT '被通知人/责任人快照',
  `channel` varchar(32) DEFAULT NULL COMMENT 'WECHAT/INBOX/APP/BACKEND/SYSTEM',
  `note` varchar(500) DEFAULT NULL,
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_key_time` (`alert_key`,`create_time`),
  KEY `idx_hospital_time` (`hospital_id`,`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='告警处置流水（只追加）';

-- 历史已关闭记录：老逻辑没有 close_mode，统一标记为强制关闭，避免前台空标签
UPDATE `alert_ack` SET `close_mode` = 'FORCE' WHERE `status` = 'CLOSED' AND `close_mode` IS NULL;
