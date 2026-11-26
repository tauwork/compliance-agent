package com.pcmvp.policy.structure.model;

import java.util.List;

/** 一次 upsert 的统计与冲突，供接口/日志使用。 */
public record PersistResult(
        int clausesInserted,
        int clausesUpdated,
        int clausesObsolete,
        int chunksInserted,
        int chunksUpdated,
        int chunksDisabled,
        int protectedChunks,
        int aiQasDeleted,
        List<String> warnings
) {

    public static PersistResult dryRun(StructuredDocument doc) {
        List<String> warnings = new java.util.ArrayList<>();
        warnings.add("dry-run: clauses=" + doc.clauses().size()
                + ", chunks=" + doc.chunks().size()
                + ", mode=" + doc.structureMode());
        warnings.addAll(doc.warnings());
        return new PersistResult(0, 0, 0, 0, 0, 0, 0, 0, warnings);
    }
}
