package io.yuan.octopus.service;

import io.yuan.octopus.infra.common.SourceExploration.Lookup;
import org.neo4j.driver.Driver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

/** Version-scoped index navigation. Hits are leads, not source evidence or runtime traces. */
@Service
public class RepositorySymbolService {
    private final RepositoryExplorationService exploration;
    private final JdbcTemplate jdbc;
    private final Driver graph;
    public RepositorySymbolService(RepositoryExplorationService exploration,JdbcTemplate jdbc,Driver graph) {
        this.exploration=exploration;this.jdbc=jdbc;this.graph=graph;
    }
    private record Scope(RepositoryExplorationService.Inventory inventory,int offset,int limit,String query) {}
    private Scope scope(RepositoryExplorationService.ExploreRequest request) {
        if(request==null || request.options()==null || request.options().query()==null || request.options().query().isBlank() || request.options().query().length()>1000)
            throw new IllegalArgumentException("请提供符号关键词或完整方法签名");
        int offset=request.options().offset()==null?0:request.options().offset(),limit=request.options().limit()==null?40:request.options().limit();
        if(offset<0 || offset>100000 || limit<1 || limit>100)throw new IllegalArgumentException("符号查询分页范围无效");
        return new Scope(exploration.inventory(request.repositoryKey(),request.branch(),request.commitId(),null),offset,limit,request.options().query());
    }
    public Lookup symbols(RepositoryExplorationService.ExploreRequest request) {
        var scope=scope(request);var ids=scope.inventory().modules().stream().map(RepositoryScopeService.Module::projectId).distinct().toList();
        var params=new ArrayList<Object>(ids);params.add(request.branch());params.add(request.commitId());
        String term="%"+scope.query().replace("!","!!").replace("%","!%").replace("_","!_")+"%";
        params.add(term);params.add(term);params.add(scope.limit()+1);params.add(scope.offset());
        var rows=jdbc.queryForList("""
                SELECT ci.project_id AS projectId, ci.qualified_name AS className, ci.source_file_path AS path,
                       mi.method_name AS methodName, mi.method_signature AS signature
                FROM class_info ci LEFT JOIN method_info mi ON mi.class_id=ci.id AND mi.commit_id=ci.commit_id
                WHERE ci.project_id IN (%s) AND ci.branch=? AND ci.commit_id=?
                  AND (ci.qualified_name LIKE ? ESCAPE '!' OR mi.method_name LIKE ? ESCAPE '!')
                ORDER BY ci.project_id,ci.qualified_name,mi.method_signature,ci.id,mi.id LIMIT ? OFFSET ?
                """.formatted(String.join(",",Collections.nCopies(ids.size(),"?"))),params.toArray());
        var matches=new ArrayList<Map<String,Object>>();
        for(var row:rows.stream().limit(scope.limit()).toList()) {
            var hit=new LinkedHashMap<>(row);hit.put("path",relative(Objects.toString(row.get("path"),""),scope.inventory().files()));matches.add(hit);
        }
        return result(request,"SYMBOL",scope,rows.size(),matches);
    }
    public Lookup references(RepositoryExplorationService.ExploreRequest request) {
        var scope=scope(request);var ids=scope.inventory().modules().stream().map(RepositoryScopeService.Module::projectId).distinct().toList();
        // Metadata resolves return types more fully than the PSI graph. Java overload identity
        // includes the owner, name and parameter types, but not the return type.
        String callable=callablePrefix(scope.query());
        try(var session=graph.session()) {
            var rows=session.run("""
                    MATCH (a:MethodNode)-[r:CALLS]->(b:MethodNode)
                    WHERE a.projectId IN $projects AND b.projectId IN $projects
                      AND a.branch=$branch AND b.branch=$branch AND a.commitId=$commit AND b.commitId=$commit
                      AND (a.signature STARTS WITH $callable OR b.signature STARTS WITH $callable)
                    RETURN DISTINCT a.projectId AS callerProjectId,a.signature AS caller,a.sourceFilePath AS callerPath,
                           b.projectId AS calleeProjectId,b.signature AS callee,b.sourceFilePath AS calleePath,
                           r.lineNumber AS line,r.callType AS kind
                    ORDER BY callerProjectId,caller,calleeProjectId,callee,line,kind SKIP $offset LIMIT $limit
                    """,Map.of("projects",ids,"branch",request.branch(),"commit",request.commitId(),"callable",callable,"offset",scope.offset(),"limit",scope.limit()+1)).list(r->r.asMap());
            var matches=rows.stream().limit(scope.limit()).map(row->{var hit=new LinkedHashMap<>(row);
                hit.put("callerPath",relative(Objects.toString(row.get("callerPath"),""),scope.inventory().files()));
                hit.put("calleePath",relative(Objects.toString(row.get("calleePath"),""),scope.inventory().files()));return (Map<String,Object>)hit;}).toList();
            return result(request,"REFERENCE",scope,rows.size(),matches);
        }
    }
    static String callablePrefix(String signature) {
        int end=signature.lastIndexOf("):");
        if(end<0 || signature.indexOf('(')<1 || end==signature.length()-2)
            throw new IllegalArgumentException("引用查询需要完整方法签名（类名、方法名、参数类型和返回类型）");
        return signature.substring(0,end+2);
    }
    static String relative(String path,List<String> files) {
        if(files.contains(path))return path;
        var matches=files.stream().filter(f->path.endsWith("/"+f)).toList();
        return matches.size()==1?matches.getFirst():null;
    }
    private static Lookup result(RepositoryExplorationService.ExploreRequest request,String kind,Scope scope,int count,List<Map<String,Object>> hits) {
        boolean complete=count<=scope.limit();
        return new Lookup(request.commitId(),kind,hits,complete?null:scope.offset()+scope.limit(),complete,
                List.of("索引仅用于导航，需 READ_FILE 核对源码；空结果不证明不存在动态调用或未索引组件，继续 SEARCH_TEXT 探索"));
    }
}
