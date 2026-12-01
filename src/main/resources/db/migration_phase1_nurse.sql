-- 第一阶段（护士端）增量迁移脚本：
-- 1. 出入量记录增加 client_request_id 及唯一索引（离线队列与弱网超时幂等防重）
-- 2. 病区增加 io_cutoff_hour（默认 7，支持 7-7 制 24h 临床统计口径，可按病区配置 0/7/8）

ALTER TABLE `intake_record`
    ADD COLUMN `client_request_id` varchar(64) DEFAULT NULL COMMENT '前端幂等请求ID（弱网/离线补传防重）' AFTER `remark`,
    ADD UNIQUE KEY `uk_intake_client_req` (`client_request_id`);

ALTER TABLE `output_record`
    ADD COLUMN `client_request_id` varchar(64) DEFAULT NULL COMMENT '前端幂等请求ID（弱网/离线补传防重）' AFTER `remark`,
    ADD UNIQUE KEY `uk_output_client_req` (`client_request_id`);

ALTER TABLE `ward`
    ADD COLUMN `io_cutoff_hour` tinyint NOT NULL DEFAULT 7 COMMENT '24小时出入量日结时间点(0-自然日, 7-07:00至次日07:00, 8-08:00至次日08:00)' AFTER `status`;
