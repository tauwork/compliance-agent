package com.pcmvp.audit.review;

/**
 * 第十二条非公开合法情形的确定性判定。
 *
 * <p>R1/R2/R3/R5 需要证明材料；R4 受 6 个月约束；R6 需要政府同意文号。
 * 返回 LAWFUL / UNLAWFUL / UNVERIFIED，null 表示不适用（非非公开）。
 */
public final class NonpublicLawfulness {

    public static final String LAWFUL = "LAWFUL";
    public static final String UNLAWFUL = "UNLAWFUL";
    public static final String UNVERIFIED = "UNVERIFIED";

    private NonpublicLawfulness() {
    }

    public static String evaluate(String leaseMethod, String reason, Integer termMonths,
                                  String support, String cityApprovalNo) {
        if (leaseMethod == null || !"NON_PUBLIC".equalsIgnoreCase(leaseMethod)) {
            return null;
        }
        if (reason == null || reason.isBlank() || "UNSPECIFIED".equalsIgnoreCase(reason)) {
            return UNLAWFUL;
        }
        switch (reason.toUpperCase()) {
            case "R4":
                return termMonths != null && termMonths <= 6 ? LAWFUL : UNLAWFUL;
            case "R6":
                return notBlank(cityApprovalNo) ? LAWFUL : UNLAWFUL;
            case "R1":
            case "R2":
            case "R3":
            case "R5":
                return "COMPLETE".equalsIgnoreCase(support) ? LAWFUL : UNVERIFIED;
            default:
                return UNLAWFUL;
        }
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
