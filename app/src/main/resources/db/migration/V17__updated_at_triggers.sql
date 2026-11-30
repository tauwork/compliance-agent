-- ============================================================
-- updated_at 触发器（对齐 MySQL 的 ON UPDATE CURRENT_TIMESTAMP）
--
-- 语义：
--   1) 只有业务列真正变化时才刷新 updated_at；
--   2) 只改派生列（content_hash/content_simhash）不刷新，等价于
--      MySQL 里 PolicyMapper.updateFingerprint 的 updated_at = updated_at；
--   3) 什么都没改时不刷新。
-- TG_ARGV 传入该表的“派生列”名单，这些列变化不触发 updated_at。
-- ============================================================

CREATE OR REPLACE FUNCTION touch_updated_at() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    new_row jsonb := to_jsonb(NEW) - 'updated_at';
    old_row jsonb := to_jsonb(OLD) - 'updated_at';
    col text;
BEGIN
    IF TG_NARGS > 0 THEN
        FOREACH col IN ARRAY TG_ARGV LOOP
            new_row := new_row - col;
            old_row := old_row - col;
        END LOOP;
    END IF;

    IF new_row IS DISTINCT FROM old_row THEN
        NEW.updated_at := now();
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_policy_touch BEFORE UPDATE ON policy
FOR EACH ROW EXECUTE FUNCTION touch_updated_at('content_hash', 'content_simhash');

CREATE TRIGGER trg_rule_touch BEFORE UPDATE ON rule
FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE TRIGGER trg_ticket_touch BEFORE UPDATE ON remediation_ticket
FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE TRIGGER trg_conversation_touch BEFORE UPDATE ON agent_conversation
FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE TRIGGER trg_model_provider_touch BEFORE UPDATE ON sys_model_provider
FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE TRIGGER trg_source_file_touch BEFORE UPDATE ON policy_source_file
FOR EACH ROW EXECUTE FUNCTION touch_updated_at();
