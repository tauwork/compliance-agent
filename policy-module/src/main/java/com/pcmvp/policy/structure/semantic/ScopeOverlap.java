package com.pcmvp.policy.structure.semantic;

import java.time.LocalDate;

/** 两份文件会不会出现在同一次预审里。静态主体/辖区维度已下线：两政策均在有效期内即提示可能重叠。 */
public final class ScopeOverlap {

    private ScopeOverlap() {
    }

    /** 政策的轻量轮廓：来源是 policy 表的 title 与生效/失效日期。 */
    public record Scope(long policyId, String title, LocalDate effectDate, LocalDate expireDate) {

        public boolean effective(LocalDate asOf) {
            if (effectDate != null && asOf.isBefore(effectDate)) {
                return false;
            }
            return expireDate == null || !asOf.isAfter(expireDate);
        }
    }

    public static boolean together(Scope left, Scope right) {
        if (left == null || right == null) {
            return false;
        }
        LocalDate now = LocalDate.now();
        return left.effective(now) && right.effective(now);
    }

    /** 提示文案：只拼标题与生效日期，不涉及主体/辖区维度。 */
    public static String label(Scope left, Scope right) {
        if (left == null && right == null) {
            return "未限定适用范围";
        }
        if (left == null) {
            return describe(right);
        }
        if (right == null) {
            return describe(left);
        }
        return "《" + left.title() + "》（" + date(left) + "生效）与《" + right.title()
                + "》（" + date(right) + "生效）管辖范围可能重叠";
    }

    private static String describe(Scope scope) {
        return "《" + scope.title() + "》（" + date(scope) + "生效）";
    }

    private static String date(Scope scope) {
        return scope.effectDate() == null ? "未注明" : scope.effectDate().toString().substring(0, 7);
    }
}
