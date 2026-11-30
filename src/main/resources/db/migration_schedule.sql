-- =========================================================
-- 护士档案扩展（能级/工龄/工号放宽）+ 排班/换班/责任组绑定表
-- 2026-11-30
-- =========================================================

-- 1. 扩展 nurse 表：放宽工号长度，增加能级与工龄
ALTER TABLE `nurse`
  MODIFY COLUMN `job_number` varchar(20) NOT NULL COMMENT '唯一工号(支持6位数字或护理员字母工号如YH138)',
  MODIFY COLUMN `role` varchar(32) NOT NULL DEFAULT 'RESPONSIBLE' COMMENT '岗位角色字典值：HEAD_NURSE(护士长), RESPONSIBLE(责任制), NIGHT_ROTATION(中夜班), PRIMARY_DUTY(主班), OTHER(其他), CARE_WORKER(护理员)',
  ADD COLUMN `nurse_level` varchar(16) DEFAULT NULL COMMENT '能级(N0/N1/N2/N3/N4/无)' AFTER `role`,
  ADD COLUMN `work_years` int DEFAULT NULL COMMENT '工龄(年)' AFTER `nurse_level`;

-- 2. 班次定义表（6个标准班次，支持两段式与隔日）
CREATE TABLE IF NOT EXISTS `shift_definition` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `hospital_id` bigint NOT NULL DEFAULT '0' COMMENT '0-平台默认，其他为医院ID',
  `shift_code` varchar(32) NOT NULL COMMENT '班次编码：DAY_7/NIGHT/DAY/SPLIT/MORNING/ELEVEN_7',
  `shift_name` varchar(32) NOT NULL COMMENT '班次名称',
  `short_name` varchar(16) NOT NULL COMMENT '排班表简称',
  `is_work_shift` tinyint NOT NULL DEFAULT '1' COMMENT '1-上班班次, 0-休假标记',
  `need_handover` tinyint NOT NULL DEFAULT '1' COMMENT '1-需要交接班, 0-无需交接',
  `cross_day` tinyint NOT NULL DEFAULT '0' COMMENT '1-跨自然日(含隔日两头班/夜班), 0-当日',
  `time_desc` varchar(128) NOT NULL COMMENT '时段文字说明',
  `segments_json` varchar(512) NOT NULL COMMENT '时段结构化JSON',
  `color` varchar(16) DEFAULT '#409EFF' COMMENT '展示色值',
  `sort_order` int NOT NULL DEFAULT '0',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '1-启用, 0-停用',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_hosp_shift_code` (`hospital_id`, `shift_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='排班班次定义表';

-- 3. 病区责任组床位配置表
CREATE TABLE IF NOT EXISTS `ward_duty_group` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `hospital_id` bigint NOT NULL DEFAULT '1' COMMENT '所属医院ID',
  `ward_id` bigint NOT NULL COMMENT '所属病区ID',
  `group_code` varchar(32) NOT NULL COMMENT '组编码：G1/G2/G3/G4',
  `group_name` varchar(32) NOT NULL COMMENT '组名称：责1/责2/责3/责4',
  `bed_start` int NOT NULL COMMENT '起始床号数字',
  `bed_end` int NOT NULL COMMENT '结束床号数字',
  `bed_range_desc` varchar(64) NOT NULL COMMENT '床位范围描述(如 1-9)',
  `sort_order` int NOT NULL DEFAULT '0',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '1-启用, 0-停用',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ward_group_code` (`ward_id`, `group_code`),
  KEY `idx_ward` (`ward_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='病区责任组床位配置表';

-- 4. 护士排班记录表
CREATE TABLE IF NOT EXISTS `nurse_schedule` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `hospital_id` bigint NOT NULL DEFAULT '1' COMMENT '所属医院ID',
  `ward_id` bigint NOT NULL COMMENT '所属病区ID',
  `nurse_id` bigint NOT NULL COMMENT '医护ID(nurse.id)',
  `schedule_date` date NOT NULL COMMENT '排班日期',
  `shift_code` varchar(32) NOT NULL COMMENT '班次编码(DAY_7/NIGHT/DAY/SPLIT/MORNING/ELEVEN_7/REST/ANNUAL_LEAVE/SICK_LEAVE)',
  `duty_group_id` bigint DEFAULT NULL COMMENT '绑定责任组ID(ward_duty_group.id)',
  `duty_group_name` varchar(32) DEFAULT NULL COMMENT '责任组名称冗余(如 责1)',
  `bed_range` varchar(64) DEFAULT NULL COMMENT '自定义管床范围(如 1-12，空则使用责任组默认范围)',
  `is_leader` tinyint NOT NULL DEFAULT '0' COMMENT '是否当班负责人(★)',
  `is_backup` tinyint NOT NULL DEFAULT '0' COMMENT '是否备班(▲)',
  `remark` varchar(128) DEFAULT NULL COMMENT '备注(如 辅/主/病假天数等)',
  `created_by` bigint DEFAULT NULL,
  `updated_by` bigint DEFAULT NULL,
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ward_nurse_date` (`ward_id`, `nurse_id`, `schedule_date`),
  KEY `idx_ward_date` (`ward_id`, `schedule_date`),
  KEY `idx_nurse_date` (`nurse_id`, `schedule_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='护士排班记录表';

-- 5. 换班/调班变更日志表
CREATE TABLE IF NOT EXISTS `nurse_schedule_swap_log` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `hospital_id` bigint NOT NULL DEFAULT '1' COMMENT '所属医院ID',
  `ward_id` bigint NOT NULL COMMENT '所属病区ID',
  `swap_type` varchar(16) NOT NULL COMMENT 'SWAP-互换, REPLACE-顶班/代班, EDIT-调整',
  `from_nurse_id` bigint NOT NULL COMMENT '原护士ID',
  `from_nurse_name` varchar(64) NOT NULL COMMENT '原护士姓名',
  `from_date` date NOT NULL COMMENT '原排班日期',
  `from_shift_before` varchar(32) DEFAULT NULL COMMENT '原护士变更前班次',
  `from_shift_after` varchar(32) DEFAULT NULL COMMENT '原护士变更后班次',
  `to_nurse_id` bigint DEFAULT NULL COMMENT '目标护士ID',
  `to_nurse_name` varchar(64) DEFAULT NULL COMMENT '目标护士姓名',
  `to_date` date DEFAULT NULL COMMENT '目标排班日期',
  `to_shift_before` varchar(32) DEFAULT NULL COMMENT '目标护士变更前班次',
  `to_shift_after` varchar(32) DEFAULT NULL COMMENT '目标护士变更后班次',
  `reason` varchar(255) DEFAULT NULL COMMENT '换班原因',
  `operator_id` bigint DEFAULT NULL COMMENT '操作人ID',
  `operator_name` varchar(64) DEFAULT NULL COMMENT '操作人姓名',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_ward_time` (`ward_id`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='排班换班/调班日志表';
