package com.ray.rag.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class BaselineDatasetTest {
    @Test void offlineLabelsArePortableAndHaveAllFourDocuments() throws Exception {
        var mapper = new ObjectMapper();
        var root = Path.of("src/test/resources/evaluation");
        var keys = Set.of("hr", "finance", "security", "engineering");
        int direct = 0, refusal = 0, followUp = 0;
        for (String line : Files.readAllLines(root.resolve("eval_dataset.jsonl"))) {
            if (line.isBlank()) continue;
            var row = mapper.readTree(line);
            assertFalse(row.get("question").asText().isBlank());
            if (!row.get("answerable").asBoolean()) {
                assertTrue(row.get("document_key").isNull());
                refusal++;
                continue;
            }
            var key = row.get("document_key").asText();
            assertTrue(keys.contains(key));
            assertTrue(Files.size(root.resolve(key + ".md")) > 0);
            if (row.get("history").isEmpty()) direct++;
            else followUp++;
        }
        assertEquals(40, direct);
        assertEquals(5, refusal);
        assertEquals(5, followUp);
    }
}
