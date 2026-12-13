-- 品牌更名：默认白标系统名称由“工商业能源管理系统”更新为“源枢能源管理平台”
UPDATE sys_white_label SET system_name = '源枢能源管理平台'
WHERE system_name = '工商业能源管理系统';
