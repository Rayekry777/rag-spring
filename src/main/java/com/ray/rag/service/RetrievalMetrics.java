package com.ray.rag.service;

import java.util.*;

/** Binary document relevance. Keep failures and unanswerable examples out of positive denominators. */
public record RetrievalMetrics(Double hit_at_5, Double recall_at_5, Double mrr,
                               Double ndcg_at_5, Double empty_correct) {
    public static RetrievalMetrics score(List<String> actual,Collection<String> expected) {
        var relevant=new HashSet<>(expected);
        var top=actual.stream().limit(5).distinct().toList();
        if (relevant.isEmpty()) return new RetrievalMetrics(null,null,null,null,top.isEmpty()?1d:0d);
        double dcg=0,ideal=0,rr=0;
        int hits=0;
        for (int i=0;i<top.size();i++) {
            if (!relevant.contains(top.get(i))) continue;
            if (++hits==1) rr=1d/(i+1);
            dcg+=1d/Math.log(i+2);
        }
        for (int i=0;i<Math.min(5,relevant.size());i++) ideal+=1d/Math.log(i+2);
        return new RetrievalMetrics(hits>0?1d:0d,(double)hits/relevant.size(),rr,dcg/ideal,null);
    }

    private static Double mean(List<RetrievalMetrics> rows, java.util.function.Function<RetrievalMetrics,Double> get) {
        var avg=rows.stream().map(get).filter(Objects::nonNull).mapToDouble(Double::doubleValue).average();
        return avg.isPresent()?avg.getAsDouble():null;
    }

    public static RetrievalMetrics average(List<RetrievalMetrics> rows) {
        return new RetrievalMetrics(mean(rows,RetrievalMetrics::hit_at_5),mean(rows,RetrievalMetrics::recall_at_5),
                mean(rows,RetrievalMetrics::mrr),mean(rows,RetrievalMetrics::ndcg_at_5),mean(rows,RetrievalMetrics::empty_correct));
    }
}
