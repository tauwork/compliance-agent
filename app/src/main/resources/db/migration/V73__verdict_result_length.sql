-- 判定结论列放宽到 16 位：UNCONFIGURED（12 位）/ UNDETERMINED（11 位）在巡检明细与单据审核记录里同样会出现。
-- precheck_opinion.result 已在 V72 放宽，这里补齐另外两张表。
ALTER TABLE inspection_finding ALTER COLUMN result TYPE VARCHAR(16);
ALTER TABLE review_record ALTER COLUMN result TYPE VARCHAR(16);
