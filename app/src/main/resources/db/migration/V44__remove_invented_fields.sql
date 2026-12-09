-- 规则字段注册表移除政策原文不存在的演示词
DELETE FROM rule_field
WHERE scenario = 'lease' AND name IN ('market_rent_ref', 'resolution_no', 'is_renewal');
