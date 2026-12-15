-- 义务抽取的自由文本字段适当放宽，避免模型输出稍长即触发 varchar(64) 落库失败
ALTER TABLE obligation ALTER COLUMN dept TYPE VARCHAR(255);
ALTER TABLE obligation ALTER COLUMN deadline TYPE VARCHAR(255);
