package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.IrValidator.require;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/** Resolves candidate APIs from server-owned repository/version identity, never browser-supplied project IDs. */
@Service
public class RepositoryPlanningContext {
    public record Scope(String repositoryKey,List<String> modulePaths,String branch,String commitId) {}
    public record Summary(Scope scope,String name,int totalOperations,int candidateOperations,
                          boolean hasAdoptedBackground,List<String> warnings) {}
    public record Resolved(List<Operation> operations,Map<String,Object> facts,Summary summary) {}
    @org.springframework.beans.factory.annotation.Autowired(required=false) private RequirementStore requirements;
    private final RepositoryCatalogClient catalog;
    private final RepositoryAnalysisService analysis;
    public RepositoryPlanningContext(RepositoryCatalogClient catalog,RepositoryAnalysisService analysis) {
        this.catalog=catalog;this.analysis=analysis;
    }
    /** An explicit module name in the goal narrows targets; source exploration remains repository-wide. */
    static Scope focus(RepositoryCatalogClient catalog,Scope selected,String goal) {
        if(selected==null || selected.modulePaths()!=null && !selected.modulePaths().isEmpty() || goal==null)return selected;
        var root=catalog.scope(selected.repositoryKey());
        if(root==null)return selected;
        var paths=root.modules().stream().map(RepositoryCatalogClient.Module::modulePath).filter(p->p!=null && !p.isBlank() && !p.equals("."))
                .distinct().filter(p->Pattern.compile("(?<![A-Za-z0-9_/-])"+Pattern.quote(p)+"(?![A-Za-z0-9_/-])").matcher(goal).find()).sorted().toList();
        return paths.isEmpty()?selected:new Scope(selected.repositoryKey(),paths,selected.branch(),selected.commitId());
    }
    public Resolved resolve(Scope selected,String search,Set<String> previousRefs) {
        require(selected!=null && selected.repositoryKey()!=null && !selected.repositoryKey().isBlank()
                && selected.repositoryKey().length()<=1000 && selected.branch()!=null && !selected.branch().isBlank()
                && selected.branch().length()<=200 && selected.commitId()!=null && selected.commitId().matches("[a-fA-F0-9]{40}"),
                "请选择仓库、分支和已分析的提交");
        var paths=selected.modulePaths()==null?List.<String>of():selected.modulePaths();
        require(paths.size()<=100 && paths.stream().allMatch(p->p!=null && !p.isBlank() && p.length()<=1000),"模块范围无效");
        var root=catalog.scope(selected.repositoryKey());
        // Remote branches have separate project IDs. Local repositories retain versions under one ID.
        var branchModules=root.modules().stream().filter(m->root.key().startsWith("repo:")
                ? selected.branch().equals(m.branch()) : m.branches().contains(selected.branch())).toList();
        require(!branchModules.isEmpty(),"该仓库分支尚未分析");
        require(branchModules.stream().map(RepositoryCatalogClient.Module::modulePath).toList().containsAll(paths),"所选模块不属于该仓库分支");
        var modules=branchModules.stream().filter(m->paths.isEmpty() || paths.contains(m.modulePath())).toList();
        var version=catalog.versions(root.key(),selected.branch()).stream().filter(v->selected.commitId().equals(v.commitId()))
                .findFirst().orElseThrow(()->new IllegalArgumentException("该仓库分支尚未分析此提交"));
        var available=new LinkedHashMap<Long,RepositoryCatalogClient.Module>();
        modules.stream().filter(m->version.projectIds().contains(m.projectId())).forEach(m->available.put(m.projectId(),m));
        var warnings=new ArrayList<String>();
        var missing=modules.stream().filter(m->!available.containsKey(m.projectId())).map(RepositoryCatalogClient.Module::modulePath).distinct().toList();
        if(!missing.isEmpty()) warnings.add("以下模块尚未分析此提交，未纳入接口发现："+String.join("、",missing));
        var operations=new LinkedHashMap<String,Operation>();int ambiguous=0;
        for(var endpoint:catalog.endpoints(selected.branch(),selected.commitId())) {
            if(!available.containsKey(endpoint.projectId()) || !selected.branch().equals(endpoint.branch()) || !selected.commitId().equals(endpoint.commitId())) continue;
            if(!Set.of("GET","POST","PUT","PATCH","DELETE","HEAD","OPTIONS").contains(Objects.toString(endpoint.httpMethod(),""))) { ambiguous++;continue; }
            var module=available.get(endpoint.projectId());
            var operation=CodeOperationFactory.create(endpoint,root.name(),module.modulePath());
            operations.putIfAbsent(operation.ref(),operation);
        }
        if(ambiguous>0) warnings.add(ambiguous+" 个入口未声明明确的 HTTP 方法，需补充契约后再参与规划");
        var tokens=terms(search);
        var preferredIds=previousRefs.stream().map(r->r.split("@",2)[0]).collect(java.util.stream.Collectors.toSet());
        var candidates=operations.values().stream().sorted(Comparator
                .<Operation>comparingInt(o->preferredIds.contains(o.operationId())?Integer.MAX_VALUE:score(o,tokens)).reversed()
                .thenComparing(Operation::ref)).limit(300).toList();
        if(operations.size()>candidates.size()) warnings.add("仓库范围包含 "+operations.size()+" 个接口，本轮根据对话和文件检索了 "+candidates.size()+" 个候选；可缩小模块范围或补充业务关键词");
        if(operations.isEmpty()) warnings.add("所选版本尚未发现可用于测试的 HTTP 接口，可以先梳理需求并补充代码分析");
        var adopted=analysis.adopted(new RepositoryAnalysisService.Request(root.key(),selected.branch(),selected.commitId(),null,null));
        boolean hasBackground=adopted!=null && "READY".equals(adopted.analysis().state()) && adopted.analysis().report()!=null;
        var facts=new LinkedHashMap<String,Object>();
        facts.put("repositoryKey",root.key());facts.put("name",root.name());facts.put("branch",selected.branch());facts.put("commitId",selected.commitId());
        facts.put("modules",modules.stream().map(m->Map.of("projectId",m.projectId(),"modulePath",m.modulePath(),"name",m.name(),"analyzed",available.containsKey(m.projectId()))).toList());
        if(hasBackground) {
            var background=adopted.analysis();
            require(root.key().equals(background.request().repositoryKey()) && selected.branch().equals(background.request().branch())
                    && selected.commitId().equals(background.request().commitId()),"仓库背景与所选代码版本不一致");
            facts.put("adoptedBackground",Map.of("taskId",Objects.toString(background.taskId(),background.id()),"report",background.report(),"clarifications",RepositoryQuestions.context(background)));
        } else warnings.add("此版本暂无已采用的仓库背景，本轮依据已分析接口目录、对话和参考文件规划");
        facts.put("warnings",warnings);facts.put("totalOperations",operations.size());
        var documented=candidates.stream().map(catalog::documented).toList();
        if(requirements!=null){facts.put("requirements",requirements.snapshot(selected,documented.stream().map(Operation::ref).collect(java.util.stream.Collectors.toSet())));facts.put("requirementPolicy",Requirements.POLICY);}
        return new Resolved(documented,facts,new Summary(selected,root.name(),operations.size(),candidates.size(),hasBackground,List.copyOf(warnings)));
    }
    private static Set<String> terms(String text) {
        var terms=new LinkedHashSet<String>();
        var matcher=Pattern.compile("[a-zA-Z0-9_/-]{2,}|[\\p{IsHan}]{2,}").matcher(text.toLowerCase(Locale.ROOT));
        while(matcher.find() && terms.size()<2000) {
            String word=matcher.group();terms.add(word);
            if(word.codePoints().allMatch(c->Character.UnicodeScript.of(c)==Character.UnicodeScript.HAN))
                for(int i=0;i+1<word.length();i++)terms.add(word.substring(i,i+2));
        }
        return terms;
    }
    private static int score(Operation operation,Set<String> terms) {
        String description=(operation.service()+" "+operation.path()+" "+operation.source().location()).toLowerCase(Locale.ROOT);
        return terms.stream().filter(description::contains).mapToInt(t->Math.min(t.length(),20)).sum();
    }
}
