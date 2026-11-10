-- =====================================================================
-- 死表清理：删除从未接线的三块功能的存储
--   device_shadow      —— DeviceShadowService（无生产调用方，仅自测试引用）
--   firmware           —— OtaService（无 Controller/调度器调用，仅自测试引用）
--   ota_task           —— OtaService
--   ota_task_device    —— OtaService
-- 执行前置核验（2026-11-02，energy_ems）：四表 count(*) 均为 0，从未被写入；
-- 无外键约束、无视图依赖这四张表。
-- 对应 Java 死代码（iot/shadow/、iot/ota/、device/decoder 旧解码器）同批删除，
-- 记录见 TECH-DEBT.md。
--
-- 回滚方式：
--   本迁移只删空表，不涉及数据迁移。如需回滚，按 V6__m2_device_lifecycle.sql
--   第 7-59 行的原始 DDL 重新执行四张表的 CREATE TABLE / CREATE INDEX 即可
--   （表内容为空，无数据可恢复；Java 侧从删除前的 git 提交恢复 iot/shadow 与
--   iot/ota 两个包）。
-- =====================================================================

DROP TABLE IF EXISTS device_shadow;
DROP TABLE IF EXISTS firmware;
DROP TABLE IF EXISTS ota_task;
DROP TABLE IF EXISTS ota_task_device;
