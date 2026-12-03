package io.yuan.octopus.scenario.generation;

import io.yuan.octopus.scenario.testing.*;
import java.util.*;
import org.springframework.stereotype.Service;
import static io.yuan.octopus.scenario.testing.IrValidator.require;

/** Freeze versioned source evidence with the generation checkpoint, before asking for cases. */
@Service
public class CaseEvidenceService {
    public record Evidence(List<RepositoryCatalogClient.SourceEvidence> sources, List<ApiTestPlanningService.Item> testItems, List<String> warnings) {
        public static Evidence empty() { return new Evidence(List.of(),List.of(),List.of()); }
    }
    private final BusinessKnowledgeStore store;
    private final RepositoryCatalogClient catalog;
    private final AgentEvidenceService designs;
    public CaseEvidenceService(BusinessKnowledgeStore store,RepositoryCatalogClient catalog,AgentEvidenceService designs) {
        this.store=store;this.catalog=catalog;this.designs=designs;
    }
    public Evidence load(TestingModel.Flow flow) {
        var operations=flow.nodes().stream().map(TestingModel.FlowNode::operationRef).distinct().map(store::operation).toList();
        if(operations.stream().allMatch(o->o.implementations().isEmpty()))return Evidence.empty();
        var design=designs.forFlow(flow,operations);
        var sources=new LinkedHashMap<String,RepositoryCatalogClient.SourceEvidence>();
        var warnings=new ArrayList<String>();
        if(design!=null)design.sources().forEach(s->sources.put(s.id(),s));
        for(var operation:operations)for(var impl:operation.implementations()) {
            var context=catalog.sourceContext(impl,operation.method(),operation.path());
            require(context.contract().projectId()==impl.projectId() && impl.branch().equals(context.contract().branch())
                    && impl.commitId().equals(context.contract().commitId()),"用例生成源码与接口版本不一致");
            for(var source:context.sources()) {
                require(source.commitId().equals(impl.commitId()),"用例生成引用了其他提交的源码");
                sources.putIfAbsent(source.id(),source);
            }
            warnings.addAll(context.warnings());
        }
        if(sources.isEmpty())warnings.add("此流程没有可读取的实现源码，仅依据已确认的预期与接口契约生成候选");
        return new Evidence(List.copyOf(sources.values()),design==null?List.of():design.testItems(),warnings.stream().distinct().toList());
    }
}
