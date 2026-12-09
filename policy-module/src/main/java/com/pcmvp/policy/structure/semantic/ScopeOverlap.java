package com.pcmvp.policy.structure.semantic;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 两份文件会不会出现在同一次预审里。主体或辖区错开的，不放在同一张审核卡上。 */
public final class ScopeOverlap {

    private ScopeOverlap() {
    }

    public static boolean together(PolicyScope left, PolicyScope right) {
        if (left == null || right == null) {
            return false;
        }
        if (left.policyId() == right.policyId()) {
            return true;
        }
        return intersects(left.subjectScope(), right.subjectScope())
                && intersects(left.propertyScope(), right.propertyScope())
                && intersects(left.transactionScope(), right.transactionScope())
                && jurisdictionsOverlap(left, right);
    }

    public static String label(PolicyScope left, PolicyScope right) {
        if (left == null && right == null) {
            return "未限定适用范围";
        }
        PolicyScope primary = left != null ? left : right;
        PolicyScope other = left != null ? right : null;
        String subject = subjectLabel(shared(primary.subjectScope(), other == null ? List.of() : other.subjectScope(), primary.subjectScope()));
        String place = sharedPlace(primary, other);
        if (subject.isBlank()) {
            return place.isBlank() ? "未限定适用范围" : place;
        }
        return place.isBlank() ? subject : subject + " · " + place;
    }

    private static boolean intersects(List<String> left, List<String> right) {
        if (left == null || left.isEmpty() || right == null || right.isEmpty()) {
            return true;
        }
        for (String item : left) {
            if (right.contains(item)) {
                return true;
            }
        }
        return false;
    }

    private static boolean jurisdictionsOverlap(PolicyScope left, PolicyScope right) {
        List<String> a = places(left);
        List<String> b = places(right);
        if (a.isEmpty() || b.isEmpty()) {
            return true;
        }
        return intersects(a, b);
    }

    private static List<String> places(PolicyScope scope) {
        if (scope.covers() != null && !scope.covers().isEmpty()) {
            return scope.covers();
        }
        if (scope.jurisdiction() == null || scope.jurisdiction().isBlank()) {
            return List.of();
        }
        return List.of(scope.jurisdiction());
    }

    private static List<String> shared(List<String> left, List<String> right, List<String> fallback) {
        if (left == null || left.isEmpty()) {
            return right == null ? List.of() : right;
        }
        if (right == null || right.isEmpty()) {
            return left;
        }
        Set<String> out = new LinkedHashSet<>();
        for (String item : left) {
            if (right.contains(item)) {
                out.add(item);
            }
        }
        if (!out.isEmpty()) {
            return List.copyOf(out);
        }
        return fallback == null ? List.of() : fallback;
    }

    private static String sharedPlace(PolicyScope primary, PolicyScope other) {
        if (other == null) {
            return first(places(primary));
        }
        List<String> common = shared(places(primary), places(other), places(primary));
        return first(common);
    }

    private static String first(List<String> values) {
        return values == null || values.isEmpty() ? "" : values.get(0);
    }

    private static String subjectLabel(List<String> subjects) {
        if (subjects == null || subjects.isEmpty()) {
            return "";
        }
        return switch (subjects.get(0)) {
            case "GOVERNMENT_UNIT" -> "政府单位";
            case "COLLECTIVE_ENTERPRISE" -> "集体企业";
            default -> subjects.get(0);
        };
    }
}
