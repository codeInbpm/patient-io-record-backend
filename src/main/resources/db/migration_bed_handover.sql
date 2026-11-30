-- =========================================================
-- 电子活页交班本 - 逐床黑红字与跨班待办表
-- 2026-11-30
-- =========================================================

CREATE TABLE IF NOT EXISTS `ward_bed_handover_note` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `hospital_id` bigint NOT NULL DEFAULT '1' COMMENT '所属医院ID',
  `ward_id` bigint NOT NULL COMMENT '所属病区ID',
  `patient_id` bigint NOT NULL COMMENT '在院病患ID',
  `bed_id` bigint DEFAULT NULL COMMENT '床位ID',
  `bed_no` varchar(20) NOT NULL COMMENT '床号冗余',
  `note_type` varchar(16) NOT NULL DEFAULT 'RED' COMMENT 'BASE-黑字底稿(持续有效), RED-红字重点(本班新变化), TODO-待办/明日检查(跨班滚存直至完成)',
  `content` varchar(500) NOT NULL COMMENT '交班速记内容',
  `is_star` tinyint NOT NULL DEFAULT '0' COMMENT '是否高危重点标星(★)',
  `shift_date` date NOT NULL COMMENT '记录日期',
  `shift_code` varchar(20) DEFAULT NULL COMMENT '记录所属班次',
  `status` varchar(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE-生效/待办中, DONE-已完成划掉, ARCHIVED-已归档',
  `done_by` bigint DEFAULT NULL COMMENT '完成人ID',
  `done_by_name` varchar(64) DEFAULT NULL COMMENT '完成人姓名',
  `done_time` datetime DEFAULT NULL COMMENT '完成时间',
  `source` varchar(20) NOT NULL DEFAULT 'MANUAL' COMMENT 'MANUAL-手工/快捷词录入, SPECIAL_SYNC-图5同步',
  `created_by` bigint DEFAULT NULL,
  `created_by_name` varchar(64) DEFAULT NULL,
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_ward_patient_status` (`ward_id`, `patient_id`, `status`),
  KEY `idx_ward_date` (`ward_id`, `shift_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='电子活页交班本-逐床黑红字与待办记录';
