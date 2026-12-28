package com.ray.rag.controller;

import com.ray.rag.exception.BizException;
import com.ray.rag.repository.KbDocumentRepository;
import com.ray.rag.service.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/web/v1")
public class WebRetrievalController {
    private final PermissionService access;
    private final RetrievalEngine engine;
    private final KbDocumentRepository documents;

    public record Probe(String question,String mode) {}
    public record Result(String mode,List<String> steps,List<WebController.Source> hits,
                         List<EvidenceGraph.Edge> edges,long latency_ms) {}
    public record Sample(String question,
            @com.fasterxml.jackson.databind.annotation.JsonDeserialize(contentUsing=WebController.IdReader.class)
            List<String> expected_document_ids) {}
    public record Batch(List<String> modes,List<Sample> cases) {}
    public record Evidence(String chunk_id,String document_id,Integer document_version,String score_type,double score) {}
    public record Detail(String question,List<String> document_ids,List<Evidence> evidence,List<String> steps,
                         RetrievalMetrics metrics,long latency_ms,String error) {}
    public record Report(String mode,int errors,long p95_ms,RetrievalMetrics metrics,List<Detail> rows) {}

    @PostMapping("/kb/{kb}/retrieval")
    public Result inspect(@PathVariable Long kb,@RequestBody Probe request) {
        var scope=access.authorizeQuery(request.question(),List.of(kb));
        long start=System.nanoTime();
        var run=engine.search(request.question().strip(),scope,request.mode());
        access.requireRead(kb);
        var hits=new ArrayList<WebController.Source>();
        var docs=documents.findAllById(run.hits().stream().map(h->h.chunk().getDocId()).distinct().toList());
        for (var hit:run.hits()) {
            var chunk=hit.chunk();
            var doc=docs.stream().filter(d->d.getId().equals(chunk.getDocId()) && d.getKbId().equals(kb)
                    && !d.getIsDeleted() && d.getVersion().equals(chunk.getDocVersion())).findFirst()
                    .orElseThrow(()->new BizException(409,"文档已变更，请重试"));
            hits.add(new WebController.Source(hit.id().toString(),doc.getId().toString(),doc.getFileName(),
                    doc.getVersion(),chunk.getPageNum(),chunk.getSectionTitle(),
                    hit.content().substring(0,Math.min(240,hit.content().length())),hits.size()+1,hit.score(),
                    hit.scoreType().name().toLowerCase(Locale.ROOT)));
        }
        return new Result(request.mode(),run.steps(),hits,run.edges(),(System.nanoTime()-start)/1_000_000);
    }

    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    private Map<String,Integer> revisions(Long kb) {
        Map<String,Integer> versions = new HashMap<>();
        jdbc.query("SELECT id,version FROM kb_document WHERE kb_id=? AND NOT is_deleted AND version>0",
                (org.springframework.jdbc.core.RowCallbackHandler) row -> versions.put(row.getString(1),row.getInt(2)),kb);
        return versions;
    }

    @PostMapping("/kb/{kb}/evaluations")
    public List<Report> evaluate(@PathVariable Long kb,@RequestBody Batch input) {
        access.requireWrite(kb);
        if (input.modes()==null || input.cases()==null || input.modes().isEmpty() || input.cases().isEmpty()
                || input.modes().size()>6 || input.cases().size()>12 || input.modes().size()*input.cases().size()>12
                || new HashSet<>(input.modes()).size()!=input.modes().size())
            throw BizException.badRequest("每次最多 12 次检索，策略不可重复");
        input.modes().forEach(RetrievalEngine::check);
        var labels=new HashSet<String>();
        for (var sample:input.cases()) {
            if (sample==null || sample.expected_document_ids()==null || sample.expected_document_ids().size()>20)
                throw BizException.badRequest("请提供期望文档");
            access.authorizeQuery(sample.question(),List.of(kb));
            labels.addAll(sample.expected_document_ids());
        }
        var published=revisions(kb);
        if (!published.keySet().containsAll(labels)) throw BizException.badRequest("期望文档须在本库发布");
        var reports=new ArrayList<Report>();
        for (var mode:input.modes()) {
            List<Detail> rows=new ArrayList<>();
            for (var sample:input.cases()) {
                access.requireWrite(kb);
                try {
                    var result=inspect(kb,new Probe(sample.question(),mode));
                    var ids=result.hits().stream().map(WebController.Source::document_id).distinct().toList();
                    var evidence=result.hits().stream().map(h->new Evidence(h.chunk_id(),h.document_id(),
                            h.document_version(),h.score_type(),h.score())).toList();
                    rows.add(new Detail(sample.question(),ids,evidence,result.steps(),
                            RetrievalMetrics.score(ids,sample.expected_document_ids()),result.latency_ms(),null));
                } catch (RuntimeException e) {
                    if (e instanceof BizException b && b.getCode()<500) throw b;
                    rows.add(new Detail(sample.question(),List.of(),List.of(),List.of(),null,0,"检索失败"));
                }
            }
            var ok=rows.stream().filter(r->r.error()==null).toList();
            var times=ok.stream().map(Detail::latency_ms).sorted().toList();
            long p95=times.isEmpty()?0:times.get((int)Math.ceil(times.size()*.95)-1);
            reports.add(new Report(mode,rows.size()-ok.size(),p95,
                    RetrievalMetrics.average(ok.stream().map(Detail::metrics).toList()),rows));
        }
        access.requireWrite(kb);
        if (!published.equals(revisions(kb))) throw new BizException(409,"评测期间文档有变更，请重新运行");
        return reports;
    }
}
