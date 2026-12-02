package com.pcmvp.agent.retrieval;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** RRF：score(chunk) = Σ_channels 1 / (k + rank_channel(chunk))，不比分数尺度。 */
public final class RrfFusion {

    private RrfFusion() {
    }

    public record Fused(long chunkId, double score, String channels,
                        Map<String, Integer> ranks, double bestRaw) {
    }

    public static List<Fused> fuse(List<List<Candidate>> channelResults, int k, boolean rrf) {
        Map<Long, Acc> acc = new LinkedHashMap<>();
        for (List<Candidate> rows : channelResults) {
            for (Candidate c : rows) {
                Acc a = acc.computeIfAbsent(c.chunkId(), id -> new Acc());
                a.ranks.put(c.channel(), c.rank());
                a.bestRaw = Math.max(a.bestRaw, c.rawScore());
                a.score += 1.0 / (Math.max(1, k) + c.rank());
            }
        }
        List<Fused> out = new ArrayList<>(acc.size());
        for (Map.Entry<Long, Acc> e : acc.entrySet()) {
            Acc a = e.getValue();
            String channels = String.join("+", a.ranks.keySet());
            double score = rrf ? a.score : (1.0 / (Math.max(1, k) + bestRank(a.ranks)));
            out.add(new Fused(e.getKey(), score, channels, Map.copyOf(a.ranks), a.bestRaw));
        }
        if (rrf) {
            out.sort(Comparator.comparingDouble(Fused::score).reversed());
        } else {
            out.sort(Comparator.<Fused>comparingInt(f -> bestRank(f.ranks()))
                    .thenComparing(Comparator.comparingDouble(Fused::bestRaw).reversed()));
        }
        return out;
    }

    private static int bestRank(Map<String, Integer> ranks) {
        return ranks.values().stream().mapToInt(Integer::intValue).min().orElse(Integer.MAX_VALUE);
    }

    private static final class Acc {
        double score;
        double bestRaw;
        final Map<String, Integer> ranks = new LinkedHashMap<>();
    }
}
