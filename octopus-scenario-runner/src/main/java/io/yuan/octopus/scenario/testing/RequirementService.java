package io.yuan.octopus.scenario.testing;

import java.util.*;
import org.springframework.stereotype.Service;
import static io.yuan.octopus.scenario.testing.IrValidator.require;

@Service
public class RequirementService {
    private final RequirementStore store;private final RepositoryPlanningContext repositories;private final FlowModelClient model;private final BusinessKnowledgeStore knowledge;
    public RequirementService(RequirementStore store,RepositoryPlanningContext repositories,FlowModelClient model,BusinessKnowledgeStore knowledge){this.store=store;this.repositories=repositories;this.model=model;this.knowledge=knowledge;}
    public Requirements.Version save(Requirements.Save request) {
        RequirementStore.validate(request);
        for(var group:request.links().stream().collect(java.util.stream.Collectors.groupingBy(l->l.scope())).entrySet()) {
            var refs=group.getValue().stream().map(Requirements.Link::operationRef).collect(java.util.stream.Collectors.toSet());
            var resolved=repositories.resolve(group.getKey(),request.title(),refs).operations().stream().map(TestingModel.Operation::ref).toList();
            require(resolved.containsAll(refs),"需求关联的 API 不属于所选仓库代码版本");
        }
        return store.save(request);
    }
    public record Recommend(RepositoryPlanningContext.Scope scope,String model) {}
    public record Match(String operationRef,List<String> clauseIds,String reason,String method,String path) {}
    public record Suggestions(List<Match> matches,String model) {}
    public Suggestions recommend(String id,Recommend request) {
        var v=store.get(id,null);require(request!=null && request.scope()!=null && v.repositoryKey().equals(request.scope().repositoryKey()),"请选择需求所属仓库的代码版本");
        var ops=repositories.resolve(request.scope(),v.title()+" "+v.originalText(),Set.of()).operations();
        var context=new LinkedHashMap<String,Object>();context.put("requirement",v);context.put("scope",request.scope());context.put("operations",ops.stream().map(o->Map.of("ref",o.ref(),"method",o.method(),"path",o.path(),"description",o.source().location())).toList());
        var stage=new ModelStage("REQUIREMENT_LINKS",new ArrayList<>());
        while(true){var response=stage.call(()->model.requirementLinks(request.model(),context));try {
            var answer=stage.parse(response,Suggestions.class);require(answer!=null && answer.matches()!=null && answer.matches().size()<=30,"需求关联建议无效");
            var clauses=v.clauses().stream().map(Requirements.Clause::id).toList();var refs=ops.stream().map(TestingModel.Operation::ref).toList();var seen=new HashSet<String>();
            for(var match:answer.matches())require(match!=null && refs.contains(match.operationRef()) && seen.add(match.operationRef()) && match.clauseIds()!=null && !match.clauseIds().isEmpty() && clauses.containsAll(match.clauseIds()) && match.reason()!=null && !match.reason().isBlank() && match.reason().length()<=2000,"推荐引用未知 API 或条款，或缺少匹配依据");
            return new Suggestions(answer.matches().stream().map(m->{var op=ops.stream().filter(o->o.ref().equals(m.operationRef())).findFirst().orElseThrow();return new Match(m.operationRef(),m.clauseIds(),m.reason(),op.method(),op.path());}).toList(),response.model());
        }catch(IllegalArgumentException | FlowFailure error){if(!stage.repair(response,Suggestions.class,error,"SEMANTIC",context))throw error;}}
    }
    public List<Map<String,Object>> impact(String id) {
        var latest=store.get(id,null);var flows=new LinkedHashMap<String,TestingModel.Flow>();
        knowledge.flows().forEach(v->flows.merge(v.definition().flowId(),v.definition(),(a,b)->a.revision()>b.revision()?a:b));
        var result=new ArrayList<Map<String,Object>>();
        for(var flow:flows.values())for(var point:flow.testPoints())if(point.design()!=null && point.design().intent()!=null) {
            var trace=RequirementTrace.report(point.design().intent(),List.of());
            for(var row:trace.clauses())if(row.clause().requirementId().equals(id))result.add(Map.of("flowId",flow.flowId(),"flowRevision",flow.revision(),"testPointId",point.id(),"title",point.title(),"clauseRef",row.clause().ref(),"checks",row.checks(),"needsReview",row.clause().revision()!=latest.revision() || latest.state().equals("RETIRED")));
        }
        return result;
    }
}
