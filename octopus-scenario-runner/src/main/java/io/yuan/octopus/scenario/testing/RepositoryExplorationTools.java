package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.infra.common.SourceExploration.*;
import java.util.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;

/** Shared tools for documentation and test design. Module selection focuses the output, not source visibility. */
final class RepositoryExplorationTools {
    static final Set<String> ACTIONS=Set.of("LIST_TREE","SEARCH_TEXT","READ_FILE","LOOKUP_SYMBOL","FIND_REFERENCES","BATCH");
    record Output(Object feedback,List<RepositoryCatalogClient.SourceEvidence> sources) {}
    static Output attempt(RepositoryCatalogClient catalog,RepositoryPlanningContext.Scope scope,String action,Options options) {
        try {return execute(catalog,scope,action,options);}
        catch(IllegalArgumentException | FlowFailure e) {
            if(Thread.currentThread().isInterrupted())throw e;
            return new Output(Map.of("status","UNRESOLVED","commitId",scope.commitId(),"issue",SourceToolIssue.describe(e,action+":"+Objects.toString(options==null?null:options.path(),""))),List.of());
        }
    }
    static void validateBatch(List<Call> calls,int remaining) {
        require(calls!=null && !calls.isEmpty() && calls.size()<=4 && calls.size()<=remaining,"批量调用需要一至四个独立查询且不超过剩余预算");
        require(calls.stream().allMatch(c->c!=null && ACTIONS.contains(c.action()) && !"BATCH".equals(c.action()) && c.options()!=null),"批量仅支持基础只读查询");
    }
    static Output batch(RepositoryCatalogClient catalog,RepositoryPlanningContext.Scope scope,List<Call> calls,int remaining) {
        validateBatch(calls,remaining);
        var outputs=new ArrayList<Object>();var sources=new ArrayList<RepositoryCatalogClient.SourceEvidence>();
        try(var workers=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var jobs=calls.stream().<java.util.concurrent.Callable<Output>>map(c->()->attempt(catalog,scope,c.action(),c.options())).toList();
            var futures=workers.invokeAll(jobs,65,java.util.concurrent.TimeUnit.SECONDS);
            for(int i=0;i<futures.size();i++) {
                Output output;
                try {output=futures.get(i).get();}
                catch(java.util.concurrent.ExecutionException | java.util.concurrent.CancellationException e) {
                    output=new Output(Map.of("status","UNRESOLVED","issue",new SourceToolIssue.Detail("SOURCE_UNAVAILABLE",calls.get(i).action(),true,"本项读取未完成，可以独立重试",List.of("RETRY"))),List.of());
                }
                outputs.add(Map.of("call",calls.get(i),"result",output.feedback()));sources.addAll(output.sources());
            }
        } catch(InterruptedException e) {Thread.currentThread().interrupt();throw new FlowFailure(FlowFailure.Code.WORKER_INTERRUPTED);}
        return new Output(Map.of("commitId",scope.commitId(),"calls",calls.size(),"results",outputs),List.copyOf(sources));
    }
    static boolean stalled(List<ApiTestPlanningService.ReadEvent> reads) {
        return reads.size()>=3 && reads.subList(reads.size()-3,reads.size()).stream()
                .allMatch(r->r.result() instanceof Map<?,?> m && "NO_PROGRESS".equals(m.get("status")));
    }
    static int cost(ApiTestPlanningService.ReadEvent event) {
        if("MODEL_DIAGNOSTIC".equals(event.action()))return 0;
        if("BATCH".equals(event.action()) && event.result() instanceof Map<?,?> map && map.get("calls") instanceof Number n)return Math.max(1,Math.min(4,n.intValue()));
        return 1;
    }
    static Map<String,Object> overview(RepositoryCatalogClient.Inventory inventory) {
        var roots=new TreeMap<String,String>();
        for(String file:inventory.files()) {int slash=file.indexOf('/');roots.put(slash<0?file:file.substring(0,slash),slash<0?"FILE":"DIRECTORY");}
        return Map.of("modules",inventory.modules(),"fileCount",inventory.files().size(),"root",roots.entrySet().stream().limit(100).map(e->Map.of("path",e.getKey(),"kind",e.getValue())).toList(),
                "rootTotal",roots.size(),"nextOffset",roots.size()>100?100:0,"instructions","从仓库根目录探索所有模块；modulePaths 仅限制目标 API，不限制读取。LIST_TREE 分页展开完整目录，SEARCH_TEXT 搜索内容，READ_FILE 按原始行号读取。目录和搜索命中是线索，行为结论必须引用读取的源码。");
    }
    static Output execute(RepositoryCatalogClient catalog,RepositoryPlanningContext.Scope scope,String action,Options options) {
        require(options!=null,"exploration 需要工具参数");
        if(action.equals("LOOKUP_SYMBOL") || action.equals("FIND_REFERENCES")) {
            var result=catalog.explore(scope,action.equals("LOOKUP_SYMBOL")?"symbols":"references",options,Lookup.class);
            require(result!=null && scope.commitId().equals(result.commitId()),"符号索引版本不匹配");
            return new Output(result,List.of());
        }
        if(action.equals("LIST_TREE")) {
            var result=catalog.explore(scope,"tree",options,Tree.class);require(result!=null && scope.commitId().equals(result.commitId()),"目录版本不匹配");
            return new Output(result,List.of());
        }
        if(action.equals("SEARCH_TEXT")) {
            var result=catalog.explore(scope,"search",options,Search.class);require(result!=null && scope.commitId().equals(result.commitId()),"搜索版本不匹配");
            return new Output(result,List.of());
        }
        require(action.equals("READ_FILE"),"未知源码工具");
        var result=catalog.explore(scope,"file",options,RepositoryCatalogClient.FileRead.class);
        require(result!=null && result.file()!=null && scope.commitId().equals(result.file().commitId()) && Objects.equals(options.path(),result.file().path()),"源码版本或路径不匹配");
        var file=result.file();var feedback=new LinkedHashMap<String,Object>();
        feedback.put("commitId",file.commitId());
        feedback.put("path",file.path());feedback.put("status",file.status());feedback.put("startLine",file.startLine());feedback.put("endLine",file.endLine());feedback.put("totalLines",file.totalLines());
        feedback.put("nextLine",file.nextLine());feedback.put("truncated",file.truncated());feedback.put("warnings",file.warnings());
        var evidence=result.evidence();
        if(evidence!=null) {
            require(scope.commitId().equals(evidence.commitId()) && file.path().equals(evidence.filePath()) && evidence.lineStart()==file.startLine() && evidence.lineEnd()==file.endLine() && evidence.text().equals(file.text()),"源码证据与读取结果不一致");
            feedback.put("evidenceId",evidence.id());
        }
        return new Output(feedback,evidence==null?List.of():List.of(evidence));
    }
}
