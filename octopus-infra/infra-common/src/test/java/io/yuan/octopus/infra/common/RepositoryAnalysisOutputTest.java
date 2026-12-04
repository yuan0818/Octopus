package io.yuan.octopus.infra.common;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RepositoryAnalysisOutputTest {
    @SuppressWarnings("unchecked")
    @Test void compactSchemaBoundsRuleShapeAndRetainsEvidenceWhitelistWithoutChangingNormalAnalysis() {
        var normal=RepositoryAnalysisOutput.schema("ANALYZE",List.of("S1"));
        var compact=RepositoryAnalysisOutput.compactSchema(List.of("S1"));
        var root=(Map<String,Object>)compact.get("properties");
        var memory=(Map<String,Object>)root.get("memory");
        var fields=(Map<String,Object>)memory.get("properties");
        var rules=(Map<String,Object>)fields.get("rules");assertEquals(6,rules.get("maxItems"));
        var rule=(Map<String,Object>)rules.get("items");var properties=(Map<String,Object>)rule.get("properties");
        var refs=(Map<String,Object>)properties.get("evidenceIds");assertEquals(List.of("S1"),((Map<String,Object>)refs.get("items")).get("enum"));
        assertEquals(normal,RepositoryAnalysisOutput.schema("ANALYZE",List.of("S1")));
        assertFalse(normal.toString().contains("maxItems=6"));
    }
}
