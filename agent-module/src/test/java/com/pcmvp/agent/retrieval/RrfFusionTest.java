package com.pcmvp.agent.retrieval;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RrfFusionTest {

    @Test
    void rrfUsesRanksNotRawScores() {
        List<Candidate> lexical = List.of(new Candidate(1, "lexical", 1, 999),
                new Candidate(2, "lexical", 2, 1));
        List<Candidate> semantic = List.of(new Candidate(2, "semantic", 1, 0.99),
                new Candidate(3, "semantic", 2, 0.98));
        List<RrfFusion.Fused> out = RrfFusion.fuse(List.of(lexical, semantic), 60, true);
        // chunk2 在两个通道都有名次，必然排第一
        assertEquals(2L, out.get(0).chunkId());
        assertTrue(out.get(0).channels().contains("lexical"));
        assertTrue(out.get(0).channels().contains("semantic"));
        assertEquals(1.0 / 61 + 1.0 / 62, out.get(0).score(), 1e-9);
    }

    @Test
    void emptyInputReturnsEmpty() {
        assertTrue(RrfFusion.fuse(List.of(), 60, true).isEmpty());
    }
}
