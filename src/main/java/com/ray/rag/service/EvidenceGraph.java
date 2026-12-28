package com.ray.rag.service;

import com.ray.rag.entity.DocChunk;
import com.ray.rag.repository.DocChunkRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.regex.Pattern;
import static com.ray.rag.service.HybridRetrieverService.ScoredChunk;

/** Extract only explicit relations. Edges disappear on chunk deletion and are never global evidence. */
@Service
@RequiredArgsConstructor
public class EvidenceGraph {
    private final NamedParameterJdbcTemplate sql;
    private final DocChunkRepository chunks;
    private final ModelProfiles profiles;

    public record Fact(String subject,String predicate,String object) {}
    public record Edge(String subject,String predicate,String object,String chunk_id,String document_id,int hop) {}
    private static final String NODE="([一-鿿A-Za-z0-9_.-]{1,80}?)";
    private static final Pattern TRIPLE=Pattern.compile("^"+NODE+
            "\\s*(?:的)?(隶属于|归属于|属于|隶属|依赖于|依赖|负责部门|负责人|负责|主管|位于|使用|关联|包含|上级|供应商|维护方|经理|->|→)\\s*(?:为|是|:|：)?\\s*"+NODE+"$");
    private static final Pattern OWNER=Pattern.compile("^"+NODE+"由"+NODE+"负责$");

    static Set<Fact> extract(String text) {
        var facts=new LinkedHashSet<Fact>();
        for (var part:text.split("[。；;，,！!？?\\r\\n]+")) {
            if (facts.size()>=32) break;
            String line=part.strip();
            if (line.length()>192) continue;
            var owner=OWNER.matcher(line);
            var match=TRIPLE.matcher(line);
            if (owner.matches()) facts.add(new Fact(owner.group(1),"负责人",owner.group(2)));
            else if (match.matches() && !match.group(1).equals(match.group(3)))
                facts.add(new Fact(match.group(1),match.group(2),match.group(3)));
        }
        return facts;
    }

    public void index(List<DocChunk> rows) {
        List<Object[]> batch=new ArrayList<>();
        for (var row:rows) for (var f:extract(row.getContent()))
            batch.add(new Object[]{row.getId(),f.subject(),f.predicate(),f.object()});
        if (!batch.isEmpty()) sql.getJdbcTemplate().batchUpdate(
                "INSERT INTO kb_graph_edge(chunk_id,subject,predicate,object) VALUES(?,?,?,?)",batch);
    }

    private List<Edge> lookup(List<Long> ids, Collection<?> keys, int hop) {
        String filter=hop==1 ? "e.chunk_id IN (:keys)" : "(e.subject IN (:keys) OR e.object IN (:keys))";
        return sql.query("""
            SELECT e.subject,e.predicate,e.object,e.chunk_id,c.doc_id
            FROM kb_graph_edge e JOIN kb_doc_chunk c ON c.id=e.chunk_id
            JOIN kb_document d ON d.id=c.doc_id AND d.kb_id=c.kb_id
            WHERE NOT d.is_deleted AND c.doc_version=d.version
            AND c.kb_id IN (:ids) AND c.embedding_space=:space AND
            """+filter+" ORDER BY e.chunk_id,e.subject,e.predicate,e.object LIMIT 128",
            Map.of("ids",ids,"keys",keys,"space",profiles.space()),
            (r,i)->new Edge(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),hop));
    }

    public List<DocChunk> expand(String question,List<Long> ids,List<ScoredChunk> base,List<Edge> edges) {
        if (base.isEmpty()) return List.of();
        var keys=base.stream().map(ScoredChunk::id).toList();
        var frontier=new LinkedHashSet<String>();
        var q=question.toLowerCase(Locale.ROOT);
        var first=lookup(ids,keys,1);
        first.sort(Comparator.comparingInt(e->keys.indexOf(Long.valueOf(e.chunk_id()))));
        for (var e:first) {
            if (edges.size()>=8) break;
            if (q.contains(e.subject().toLowerCase(Locale.ROOT))) frontier.add(e.object());
            else if (q.contains(e.object().toLowerCase(Locale.ROOT))) frontier.add(e.subject());
            else continue;
            edges.add(e);
        }
        if (frontier.isEmpty()) return List.of();
        var visited=new HashSet<String>();
        edges.forEach(e->visited.add(e.chunk_id()));
        for (var e:lookup(ids,frontier,2)) {
            if (edges.size()>=16) break;
            if (!visited.contains(e.chunk_id())) edges.add(e);
        }
        var order=edges.stream().map(e->Long.valueOf(e.chunk_id())).distinct().toList();
        return chunks.findByIds(order).stream().sorted(Comparator.comparingInt(c->order.indexOf(c.getId()))).toList();
    }
}
