package io.yuan.octopus.scenario.testing;

import java.util.*;
import org.springframework.stereotype.Service;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;

/** Read one version's canonical contract and case coverage, without creating a test configuration. */
@Service
public class ApiCatalogDetailService {
    private final BusinessKnowledgeStore store;
    private final RepositoryCatalogClient catalog;

    public ApiCatalogDetailService(BusinessKnowledgeStore store, RepositoryCatalogClient catalog) {
        this.store = store;
        this.catalog = catalog;
    }

    public record Request(String operationRef, RepositoryCatalogClient.Endpoint endpoint, String project, String module) {}
    public record Detail(Operation operation, String status, List<String> warnings, boolean covered,
                         ApiDocumentationService.Document document) {}

    public Detail detail(Request request) {
        require(request != null && (request.endpoint() != null) != (request.operationRef() != null && !request.operationRef().isBlank()),
                "请选择一个 API 实现版本或接口版本");
        Operation operation;
        if (request.endpoint() != null) {
            require(request.project() != null && request.module() != null, "API 缺少项目与模块");
            operation = CodeOperationFactory.create(request.endpoint(), request.project(), request.module());
        } else operation = store.operation(request.operationRef());
        var warnings = new ArrayList<String>();
        if (Set.of("ANALYZED_CODE", "ENDPOINT", "CODE_CONTRACT").contains(operation.source().kind())) {
            require(operation.implementations().size() == 1, "代码 API 需要唯一的实现版本");
            var facts = catalog.contractSnapshot(operation.implementations().getFirst(), operation.method(), operation.path());
            operation = CodeOperationFactory.withContract(operation, facts.context().contract());
            warnings.addAll(facts.context().warnings());
            warnings.addAll(facts.context().contract().warnings());
        }
        boolean available = operation.requestSchema() != null && operation.responseSchema() != null && !operation.responseSchema().isEmpty();
        var document = available ? ApiDocumentationService.exportContracts(operation.method() + " " + operation.path(), List.of(operation)) : null;
        if (!available) warnings.add("该版本尚无完整契约，请生成 API 文档或导入契约");
        return new Detail(operation, !available || unresolved(operation.requestSchema()) || unresolved(operation.responseSchema()) ? "PARTIAL" : "COMPLETE",
                warnings.stream().distinct().toList(), covered(operation, store.operations(), store.flows()), document);
    }

    private static boolean unresolved(Object value) {
        if (value instanceof Map<?, ?> map) return Boolean.TRUE.equals(map.get("x-octopus-unresolved")) || map.values().stream().anyMatch(ApiCatalogDetailService::unresolved);
        return value instanceof List<?> list && list.stream().anyMatch(ApiCatalogDetailService::unresolved);
    }

    static boolean covered(Operation target, List<Operation> operations, List<FlowRevision> revisions) {
        var matching = new HashSet<String>();
        operations.stream().filter(o -> sameApi(target, o)).forEach(o -> matching.add(o.ref()));
        var latest = new HashMap<String, Flow>();
        revisions.forEach(r -> latest.merge(r.definition().flowId(), r.definition(), (a, b) -> a.revision() >= b.revision() ? a : b));
        for (var flow : latest.values()) for (var point : flow.testPoints()) {
            var calls = flow.steps() == null ? flow.nodes() : OrderedFlows.prefix(flow, point).stream().flatMap(s -> s.calls().stream()).toList();
            if (calls.stream().anyMatch(c -> matching.contains(c.operationRef()))) return true;
        }
        return false;
    }

    private static boolean sameApi(Operation a, Operation b) {
        if (a.ref().equals(b.ref())) return true;
        if (!a.method().equals(b.method()) || !a.path().equals(b.path())) return false;
        // Source revisions of the same implementation can differ as the contract analyzer improves.
        return a.implementations().stream().anyMatch(x -> b.implementations().stream().anyMatch(y ->
                x.projectId() == y.projectId() && x.branch().equals(y.branch()) && x.commitId().equals(y.commitId())
                        && x.signature().replaceAll("\\s+", "").equals(y.signature().replaceAll("\\s+", ""))));
    }
}
