-- 事实快照随意见单保存，巡检重放这份快照，不再重新理解单据。
ALTER TABLE precheck_opinion ADD COLUMN fact_snapshot TEXT;

-- 单据审核增加「无法判定 / 未配置规则」，原 VARCHAR(8) 放不下。
ALTER TABLE review_record ALTER COLUMN result TYPE VARCHAR(16);
