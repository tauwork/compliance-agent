-- 企业租赁制度在场解析：政策归属企业两列。
-- 公共政策两列为 NULL；企业制度类政策由启动期回填任务/入库解析填充，允许人工修正。
-- 不新增 subject_scope/property_scope/jurisdiction/covers 等列（静态过滤链已下线）。
ALTER TABLE policy ADD COLUMN owner_company VARCHAR(255) NULL;
ALTER TABLE policy ADD COLUMN owner_company_key VARCHAR(64) NULL;
