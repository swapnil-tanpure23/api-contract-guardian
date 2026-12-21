package com.example.apiguardian.knowledge.domain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Weighted reciprocal-rank fusion: score(d) = Σ weight / (k + rank). Ties keep first-seen order. */
public final class RankFusion {

    public static final int K = 60;

    public record Ranked<T>(T item, double score) {
    }

    private RankFusion() {
    }

    public static <T> List<Ranked<T>> fuse(List<List<T>> lists, List<Double> weights) {
        Map<T, Double> scores = new LinkedHashMap<>();
        for (int l = 0; l < lists.size(); l++) {
            List<T> list = lists.get(l);
            for (int rank = 0; rank < list.size(); rank++) {
                scores.merge(list.get(rank), weights.get(l) / (K + rank + 1), Double::sum);
            }
        }
        List<Ranked<T>> out = new ArrayList<>();
        scores.forEach((item, score) -> out.add(new Ranked<>(item, score)));
        out.sort(Comparator.comparingDouble((Ranked<T> r) -> -r.score()));
        return out;
    }
}
