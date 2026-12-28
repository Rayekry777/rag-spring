package com.ray.rag.repository;


import com.ray.rag.entity.IndexTask;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface IndexTaskRepository extends JpaRepository<IndexTask, Long> {

    java.util.List<IndexTask> findByDocIdAndTargetVersionIsNotNullOrderByTargetVersionDesc(Long docId);
    Optional<IndexTask> findByDocIdAndTargetVersion(Long docId, Integer targetVersion);

    @org.springframework.data.jpa.repository.Query(value = """
        SELECT t.* FROM kb_index_task t JOIN kb_document d ON d.id=t.doc_id
        WHERE (cast(:requested as bigint) IS NULL OR t.id=:requested) AND t.target_version=d.desired_version AND NOT d.is_deleted
          AND ((t.status='PENDING' AND t.due_at<=LOCALTIMESTAMP)
            OR (t.status='RUNNING' AND t.lease_until<=LOCALTIMESTAMP))
        ORDER BY t.due_at,t.id LIMIT 1 FOR UPDATE OF d,t SKIP LOCKED
        """, nativeQuery = true)
    Optional<IndexTask> claimNext(@org.springframework.data.repository.query.Param("requested") Long requested);

    Optional<IndexTask> findTopByDocIdOrderByCreatedAtDesc(Long docId);
}