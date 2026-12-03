-- ============================================================
-- V22：内置档位（E1..E6）的 DB 层冻结
--
-- 背景：V21 之后，"E6 永远指代同一组参数"只在应用层
-- （EvalTierService.update 对 builtin 的拒绝）成立，SQL 层
-- UPDATE eval_tier SET overrides=... WHERE code='E1' 是能成功的。
--
-- 为什么必须补到 DB 层：
--   eval_run.config_snapshot 只保证"这一 run 的实参可追溯"，但报告里给人看的是
--   experiment_label='E6'。一旦 E6 的定义被改过，两份都标 E6 的报告就在同一个
--   名字下装着两套参数——这不是可追溯性问题，是**名字本身失真**。
--   历史保底（config_snapshot）不能替代命名稳定性（档位定义不可变）。
--
-- 允许改：name / description / enabled / sort_order（不影响参数语义）
-- 禁止改：code / overrides / builtin / deleted
--         —— deleted 也必须禁：逻辑删除内置档位会让 resolveTiers 静默少一档，
--            等价于改了"全部已启用档位"这个集合。
-- 物理 DELETE 一律禁止（V21 的 eval_run_guard 已禁 DELETE，这里对齐）。
--
-- 注意：本文件与 V21 分开，避免动 V21 造成 Flyway checksum 冲突。
-- 触发器命名 trg_eval_tier_builtin_guard 按字母序先于 trg_eval_tier_touch 触发，
-- 因此 guard 看到的 NEW.updated_at 还是旧值；updated_at 已从比较中排除，无影响。
-- ============================================================

CREATE OR REPLACE FUNCTION eval_tier_builtin_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    IF OLD.builtin THEN
      RAISE EXCEPTION '内置档位 % 禁止物理删除', OLD.code;
    END IF;
    RETURN OLD;
  END IF;

  -- 内置档位：允许改 name/description/enabled/sort_order，禁止改 code/overrides/builtin/deleted
  IF OLD.builtin THEN
    IF (to_jsonb(NEW) - 'name' - 'description' - 'enabled' - 'sort_order' - 'updated_at')
       IS DISTINCT FROM
       (to_jsonb(OLD) - 'name' - 'description' - 'enabled' - 'sort_order' - 'updated_at') THEN
      RAISE EXCEPTION
        '内置档位 % 不可修改 code / overrides / builtin / deleted（只允许改 name、description、enabled、sort_order）；要改参数请新建档位——历史 run 靠 code 指代语义',
        OLD.code;
    END IF;
  END IF;

  RETURN NEW;
END $$;

CREATE TRIGGER trg_eval_tier_builtin_guard BEFORE UPDATE OR DELETE ON eval_tier
  FOR EACH ROW EXECUTE FUNCTION eval_tier_builtin_guard();

-- 附注（不属于本迁移的执行内容，写在这里因为改的是同一块语义）：
--   Java 侧 ModelTypes.normalize()（llm-module/.../ModelTypes.java:20 default -> LLM）
--   会把未知类型和 null 一律归到 LLM。因此它**不得用于权限/类型校验**，
--   只可用于"前端传了个奇怪的值，展示层兜底到最常见的那个"。
--   类型校验必须取原始值做严格比较（参见 EvalExperimentService.checkLlmProviders）。
