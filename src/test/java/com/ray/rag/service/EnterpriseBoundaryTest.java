package com.ray.rag.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.rag.entity.*;
import com.ray.rag.exception.BizException;
import com.ray.rag.repository.*;
import com.ray.rag.security.UserContext;
import com.ray.rag.service.HybridRetrieverService.ScoredChunk;
import com.ray.rag.service.HybridRetrieverService.ScoreType;
import com.ray.rag.service.loader.CitationParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EnterpriseBoundaryTest {
    private final KnowledgeBaseRepository bases = mock(KnowledgeBaseRepository.class);
    private final KbDocumentRepository docs = mock(KbDocumentRepository.class);
    private final KbPermissionRepository grants = mock(KbPermissionRepository.class);
    private final PermissionService access = new PermissionService(grants, bases, docs);

    @AfterEach void clear() { UserContext.clear(); }

    @Test void scopeIsFailClosed() {
        var open = new KnowledgeBase();
        open.setIsPublic(true);
        when(bases.findById(1L)).thenReturn(Optional.of(open));
        when(bases.findById(2L)).thenReturn(Optional.of(new KnowledgeBase()));
        assertEquals(401, assertThrows(BizException.class, () -> access.requireRead(1L)).getCode());
        UserContext.set(8L, "", "MEMBER");
        assertEquals(List.of(1L), access.authorizeQuery("Q", List.of(1L, 1L)));
        assertThrows(BizException.class, () -> access.requireWrite(1L));
        assertThrows(BizException.class, () -> access.requireAll(List.of(1L, 2L)));
        assertThrows(BizException.class, () -> access.authorizeQuery(" ", List.of(1L)));
        verify(grants, never()).existsByKbIdAndSubjectTypeAndSubjectIdAndPermissionIn(
                anyLong(), eq("DEPARTMENT"), anyString(), anyList());
    }

    @Test void adminCannotReadDeletedOrMismatchedDocuments() {
        UserContext.set(5L, "A", "ADMIN");
        var kb = new KnowledgeBase();
        when(bases.findById(1L)).thenReturn(Optional.of(kb));
        var doc = new KbDocument();
        doc.setKbId(2L);
        when(docs.findById(3L)).thenReturn(Optional.of(doc));
        assertThrows(BizException.class, () -> access.requireDocument(1L, 3L, false));
        kb.setIsDeleted(true);
        assertThrows(BizException.class, () -> access.requireRead(1L));
    }

    @Test void sessionsRemainPrivateAndBoundToOriginalScope() {
        var sessions = mock(ChatSessionRepository.class);
        var chat = new ChatSessionService(sessions, mock(ChatMessageRepository.class), new ObjectMapper(), access, mock(AccountService.class));
        var session = new ChatSession();
        session.setUserId(7L);
        session.setKbIds("[1]");
        when(sessions.findById("s")).thenReturn(Optional.of(session));
        when(bases.findById(1L)).thenReturn(Optional.of(new KnowledgeBase()));
        UserContext.set(5L, "A", "ADMIN");
        assertThrows(BizException.class, () -> chat.getHistory("s"));
        UserContext.set(7L, "A", "ADMIN");
        assertEquals(409, assertThrows(BizException.class,
                () -> chat.getOrCreateSession("s", List.of(2L))).getCode());
        UserContext.set(7L, "A", "MEMBER");
        assertFalse(chat.visible(session));
    }

    @Test void changedRolePreventsPersistingAnInFlightAnswer() {
        var accounts = mock(AccountService.class);
        var messages = mock(ChatMessageRepository.class);
        var chat = new ChatSessionService(mock(ChatSessionRepository.class), messages,
                new ObjectMapper(), access, accounts);
        UserContext.set(7L, "A", "ADMIN");
        when(accounts.requireEnabled(7L)).thenReturn(new AccountService.Principal(7L, "A", "MEMBER"));
        assertThrows(BizException.class, () -> chat.saveMessage("s", "q", "a", "[]", 12));
        verifyNoInteractions(messages);
    }

    @Test void rrfIsNotRerankerConfidence() {
        var filter = new ConfidenceFilter();
        ReflectionTestUtils.setField(filter, "minScore", 0.5);
        var rank = new ScoredChunk(new DocChunk(), 0.01);
        assertEquals(List.of(rank), filter.filter(List.of(rank, new ScoredChunk(new DocChunk(), 0.2,
                ScoreType.RERANK), new ScoredChunk(new DocChunk(), Double.NaN))));
    }

    @Test void sourcesMustExistInTheCurrentDocumentVersion() {
        var builder = new SourceBuilder(new CitationParser(), docs, new ObjectMapper());
        var doc = new KbDocument();
        doc.setId(9L);
        doc.setKbId(1L);
        doc.setVersion(1);
        doc.setIsDeleted(false);
        var chunk = new DocChunk();
        chunk.setKbId(1L);
        chunk.setDocId(9L);
        chunk.setDocVersion(1);
        chunk.setContent("a");
        when(docs.findAllById(any())).thenReturn(List.of(doc));
        var items = List.of(new ScoredChunk(chunk, 0.01));
        assertTrue(builder.buildSources("a", items).isEmpty());
        assertTrue(builder.buildSources("[参考1][参考2]", items).isEmpty());
        assertEquals(1, builder.buildSources("[参考1]", items).getFirst().getDocumentVersion());
        doc.setVersion(2);
        assertTrue(builder.buildSources("[参考1]", items).isEmpty());
    }
}
