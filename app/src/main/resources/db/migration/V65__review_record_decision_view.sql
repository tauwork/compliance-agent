-- 审核记录存档判定视图：点击记录可回看当时的命中全貌（decisionView JSON），旧记录为空
ALTER TABLE review_record ADD COLUMN decision_view TEXT;
