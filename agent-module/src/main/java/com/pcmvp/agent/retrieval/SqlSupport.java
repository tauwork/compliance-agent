package com.pcmvp.agent.retrieval;

import java.util.ArrayList;
import java.util.List;

final class SqlSupport {

    private SqlSupport() {
    }

    static String in(int n) {
        if (n <= 0) return "NULL";
        return String.join(",", java.util.Collections.nCopies(n, "?"));
    }

    static List<Object> args(List<Long> ids) {
        return new ArrayList<>(ids);
    }
}
