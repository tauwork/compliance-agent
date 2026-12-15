package com.pcmvp.rule.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/** 判断标准的比较：条件相同即同一规则，条件多出来的一条范围更窄。 */
public final class RuleCanonical {

    private static final ObjectMapper JSON = new ObjectMapper();

    private RuleCanonical() {
    }

    public static String of(String dsl) {
        List<String> terms = terms(dsl);
        terms.sort(Comparator.naturalOrder());
        return String.join("\n", terms);
    }

    public static boolean same(String left, String right) {
        return of(left).equals(of(right));
    }

    /** narrow 包含 wide 的全部条件，并且至少多一条。 */
    public static boolean narrower(String narrow, String wide) {
        List<String> n = terms(narrow);
        List<String> w = terms(wide);
        if (n.size() <= w.size() || w.isEmpty()) {
            return false;
        }
        return n.containsAll(w);
    }

    public static List<String> terms(String dsl) {
        List<String> out = new ArrayList<>();
        if (dsl == null || dsl.isBlank()) {
            return out;
        }
        try {
            JsonNode arr = JSON.readTree(dsl);
            if (arr == null || !arr.isArray()) {
                out.add(dsl);
                return out;
            }
            for (JsonNode c : arr) {
                StringBuilder term = new StringBuilder();
                term.append(c.path("field").asText()).append('|')
                        .append(c.path("op").asText()).append('|')
                        .append(c.path("value").toString());
                List<String> extraKeys = new ArrayList<>();
                c.fieldNames().forEachRemaining(key -> {
                    if (!"field".equals(key) && !"op".equals(key) && !"value".equals(key)) {
                        extraKeys.add(key);
                    }
                });
                extraKeys.sort(Comparator.naturalOrder());
                for (String key : extraKeys) {
                    term.append('|').append(key).append('=').append(c.path(key).toString());
                }
                out.add(term.toString());
            }
        } catch (Exception e) {
            out.add(dsl);
        }
        return out;
    }

    public static String fingerprint(String type, String... parts) {
        String raw = type + "\n" + String.join("\n", parts);
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return type + ":" + HexFormat.of().formatHex(hash, 0, 12);
        } catch (Exception e) {
            return type + ":" + Integer.toHexString(raw.hashCode());
        }
    }
}
