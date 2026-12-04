package io.yuan.octopus.scenario.testing;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;

class ApiCatalogDetailTest {
    final BusinessKnowledgeStore store = mock(BusinessKnowledgeStore.class);
    final RepositoryCatalogClient catalog = mock(RepositoryCatalogClient.class);
    final ApiCatalogDetailService service = new ApiCatalogDetailService(store, catalog);
    final RepositoryCatalogClient.Endpoint endpoint = new RepositoryCatalogClient.Endpoint(11, "main", "a".repeat(40), "app.Api.tags(Long):List<String>", "GET", "/tags/{id}");
    final Operation base = CodeOperationFactory.create(endpoint, "Octopus", "api");

    @Test void detailReadsCurrentSourceFactsWithoutChoosingHistoricalConfigsOrMutatingCases() {
        var contract = new RepositoryCatalogClient.Contract(11, endpoint.branch(), endpoint.commitId(), endpoint.signature(), endpoint.httpMethod(), endpoint.path(),
                Map.of("path.id", new Port("path", "id", "integer", true, null)), Map.of("type", "object"),
                Map.of("200", Map.of("type", "array", "items", Map.of("type", "string")), "404", Map.of("type", "object", "x-octopus-unresolved", true)), List.of("错误响应字段待解析"));
        when(catalog.contractSnapshot(any(), anyString(), anyString())).thenReturn(new ApiContractSnapshotStore.Snapshot("key", 4, "digest",
                new RepositoryCatalogClient.SourceContext(contract, List.of(), List.of())));
        when(store.operations()).thenReturn(List.of(base));
        when(store.flows()).thenReturn(List.of());
        var result = service.detail(new ApiCatalogDetailService.Request(null, endpoint, "Octopus", "api"));
        assertEquals(CodeOperationFactory.withContract(base, contract), result.operation());
        assertEquals("integer", result.operation().inputs().get("path.id").type());
        assertEquals("PARTIAL", result.status()); assertFalse(result.covered());
        assertEquals(List.of("错误响应字段待解析"), result.warnings()); assertNotNull(result.document());
        verify(store, never()).saveOperation(any()); verify(store, never()).saveDraft(any());
        verify(catalog).contractSnapshot(base.implementations().getFirst(), "GET", "/tags/{id}");
    }

    @Test void coverageRequiresACurrentSavedCaseAndHonorsOrderedEarlyTermination() {
        var other = TestingFixtures.login();
        var first = call("first", other); var second = call("second", base);
        var point = new TestPoint("case", "case", List.of("first"), Map.of(), Map.of(), null, "s1");
        var early = new Flow("flow", 2, "flow", Map.of(), null, List.of(), List.of(), List.of(point),
                List.of(new FlowStep("s1", "first", "SERIAL", List.of(first)), new FlowStep("s2", "second", "SERIAL", List.of(second))));
        var old = new Flow("flow", 1, "old", Map.of(), List.of(second), List.of(), List.of(), List.of(point));
        assertFalse(ApiCatalogDetailService.covered(base, List.of(base, other), List.of(revision(old), revision(early))));
        assertTrue(ApiCatalogDetailService.covered(other, List.of(base, other), List.of(revision(early))));
        var noCases = early.withCalls(early.nodes(), List.of());
        assertFalse(ApiCatalogDetailService.covered(other, List.of(base, other), List.of(revision(noCases))));
    }

    @Test void coverageMatchesCodeVersionsAcrossContractRevisionsButNotOtherCommitsBranchesModulesOrRoutes() {
        var documented = CodeOperationFactory.withContract(base, Map.of(), Map.of("type", "object"), Map.of("200", Map.of("type", "string")));
        var flow = new Flow("flow", 1, "flow", Map.of(), List.of(call("call", base)), List.of(), List.of(),
                List.of(new TestPoint("case", "case", List.of("call"), Map.of(), Map.of(), null)));
        assertTrue(ApiCatalogDetailService.covered(documented, List.of(base), List.of(revision(flow))));
        for (var e : List.of(
                new RepositoryCatalogClient.Endpoint(11, "main", "b".repeat(40), endpoint.signature(), "GET", endpoint.path()),
                new RepositoryCatalogClient.Endpoint(11, "release", endpoint.commitId(), endpoint.signature(), "GET", endpoint.path()),
                new RepositoryCatalogClient.Endpoint(12, "main", endpoint.commitId(), endpoint.signature(), "GET", endpoint.path()),
                new RepositoryCatalogClient.Endpoint(11, "main", endpoint.commitId(), endpoint.signature(), "POST", endpoint.path()),
                new RepositoryCatalogClient.Endpoint(11, "main", endpoint.commitId(), endpoint.signature(), "GET", "/other"))) {
            assertFalse(ApiCatalogDetailService.covered(CodeOperationFactory.create(e, "Octopus", "api"), List.of(base), List.of(revision(flow))));
        }
    }

    @Test void importedContractUsesExplicitRevisionAndMissingSchemasStayUnknown() {
        var manual = TestingFixtures.login();
        when(store.operation(manual.ref())).thenReturn(manual);
        when(store.operations()).thenReturn(List.of(manual)); when(store.flows()).thenReturn(List.of());
        var result = service.detail(new ApiCatalogDetailService.Request(manual.ref(), null, null, null));
        assertEquals(manual, result.operation()); assertFalse(result.covered()); assertNotNull(result.document());
        var missing = new Operation(manual.operationId(), "missing", manual.system(), manual.service(), manual.method(), manual.path(),
                manual.inputs(), null, null, List.of(), manual.source(), manual.requiresCapabilities(), null);
        when(store.operation(missing.ref())).thenReturn(missing);
        var partial = service.detail(new ApiCatalogDetailService.Request(missing.ref(), null, null, null));
        assertEquals("PARTIAL", partial.status()); assertNull(partial.document());
        assertNull(partial.operation().responseSchema()); assertFalse(partial.warnings().isEmpty());
        verifyNoInteractions(catalog);
        assertThrows(IllegalArgumentException.class, () -> service.detail(new ApiCatalogDetailService.Request(manual.ref(), endpoint, "p", "m")));
    }

    private static FlowRevision revision(Flow flow) { return new FlowRevision(flow, "hash", "DRAFT", null, null); }
    private static FlowNode call(String id, Operation operation) { return new FlowNode(id, id, operation.ref(), Map.of(), List.of(), List.of(), 0); }
}
