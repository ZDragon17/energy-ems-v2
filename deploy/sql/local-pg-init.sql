-- 本机 PG 初始化（超管执行，幂等）：建非超管 energy 角色 + energy_ems 库 + TimescaleDB 扩展 + 内部序列授权。
-- 用法：psql -h 127.0.0.1 -U postgres -d postgres -v pw='应用密码(=.env 的 DB_PASSWORD)' -f deploy/sql/local-pg-init.sql
--
-- 为什么要由超管预建扩展并授权：V56 会遍历库内全部序列 setval，包含 TimescaleDB 内部序列（属主 postgres）；
-- 非超管 energy 若自己建扩展则无权操作这些序列，V56 报 42501。应用保持非超管是为了不绕过 RLS。
-- 前置：PG 已安装 TimescaleDB 并设置 shared_preload_libraries = 'timescaledb'。

SELECT format('CREATE ROLE energy LOGIN PASSWORD %L', :'pw')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'energy') \gexec

SELECT 'CREATE DATABASE energy_ems OWNER energy ENCODING ''UTF8'''
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'energy_ems') \gexec

\connect energy_ems

CREATE EXTENSION IF NOT EXISTS timescaledb;

GRANT USAGE ON SCHEMA _timescaledb_catalog, _timescaledb_internal TO energy;
GRANT SELECT ON ALL TABLES IN SCHEMA _timescaledb_catalog, _timescaledb_internal TO energy;
GRANT USAGE, UPDATE ON ALL SEQUENCES IN SCHEMA _timescaledb_catalog, _timescaledb_internal TO energy;
