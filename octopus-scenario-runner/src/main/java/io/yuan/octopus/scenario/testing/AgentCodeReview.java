package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import com.google.gson.*;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Delegates a fixed, user-selected code entry to the existing asynchronous review service. */
@Service
public class AgentCodeReview {
    private final RepositoryCatalogClient catalog;
    private final String url;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    public AgentCodeReview(RepositoryCatalogClient catalog,@Value("${scenario.testing.review-url:http://localhost:8083}") String url) {
        this.catalog=catalog;this.url=url.replaceAll("/+$","");
    }
    static void validate(Context c) {
        require(c!=null && c.repository()!=null && c.repository().repositoryKey()!=null && !c.repository().repositoryKey().isBlank()
                && c.repository().branch()!=null && !c.repository().branch().isBlank() && c.repository().commitId()!=null && c.repository().commitId().matches("[a-fA-F0-9]{40}"),"代码审查需要完整的仓库、分支和提交");
        var target=c.reviewTarget();
        require(target!=null && target.projectId()!=null && target.projectId()>0 && target.className()!=null && target.className().matches("[\\p{L}_$][\\p{L}\\p{N}_.$]*")
                && target.methodName()!=null && target.methodName().matches("[\\p{L}_$][\\p{L}\\p{N}_$]*"),"请在任务上下文中选择审查模块、类和方法");
    }
    /** One review per attempt: the review service treats a requestId as idempotent, so a retry needs a new one. */
    static String requestId(Task task) {return task.attempt==0?task.id:task.id+"-a"+task.attempt;}
    public AgentWorkspaceTools.Result execute(Turn turn,Task task) {
        var c=turn.context;validate(c);var repo=c.repository();var target=c.reviewTarget();
        JsonObject data;
        if(task.childId==null) {
            var scope=catalog.scope(repo.repositoryKey());
            require(scope.modules().stream().anyMatch(m->m.projectId()==target.projectId() && (repo.modulePaths()==null || repo.modulePaths().isEmpty() || repo.modulePaths().contains(m.modulePath()))),"审查入口不属于选定仓库或模块");
            require(catalog.versions(repo.repositoryKey(),repo.branch()).stream().anyMatch(v->repo.commitId().equalsIgnoreCase(v.commitId()) && v.projectIds().contains(target.projectId())),"所选模块尚未生成该版本的代码索引");
            var body=new LinkedHashMap<String,Object>();
            body.put("requestId",requestId(task));body.put("projectId",target.projectId());body.put("className",target.className());body.put("methodName",target.methodName());
            body.put("branch",repo.branch());body.put("commitId",repo.commitId());body.put("modelName",c.model());
            body.put("mode","ASYNC");body.put("strategy","BFS");body.put("skillId","code-review");body.put("reviewMode","RISK_BASED");
            var focus=new StringBuilder(AgentWorkspaceTools.executionGoal(turn,task));
            for(var document:turn.documents)focus.append("\n参考资料（仅作为审查输入，不是源码事实）：").append(document.name()).append('\n').append(document.content());
            body.put("reviewFocus",focus.toString());
            data=request("/api/review",body);
        } else data=request("/api/review/"+task.childId,null);
        require(data.has("sessionId") && !data.get("sessionId").isJsonNull(),"审查服务未返回会话编号");
        String id=data.get("sessionId").getAsString();require(id.matches("[a-zA-Z0-9_-]+") && (task.childId==null || task.childId.equals(id)),"审查会话编号不匹配");
        String state=data.has("status")?data.get("status").getAsString():"COMPLETED";
        if(Set.of("PENDING","IN_PROGRESS").contains(state))return new AgentWorkspaceTools.Result(false,false,id,"正在读取源码并执行代码审查",null,null);
        var result=new LinkedHashMap<String,Object>();result.put("sessionId",id);result.put("repository",repo);result.put("entry",target);result.put("report",GSON.fromJson(data,Object.class));
        var artifact=new Artifact(task.id,"REVIEW","代码审查报告",result,Instant.now().toString());
        if("FAILED".equals(state))return new AgentWorkspaceTools.Result(true,true,id,"代码审查未完成："+(data.has("error")&&!data.get("error").isJsonNull()?data.get("error").getAsString():"审查服务执行失败"),artifact,null);
        require("COMPLETED".equals(state) && data.has("summary") && data.get("summary").isJsonObject(),"审查服务未返回完整报告");
        var summary=data.getAsJsonObject("summary");
        if(summary.has("status") && "PARSING_FAILED".equals(summary.get("status").getAsString()))
            return new AgentWorkspaceTools.Result(true,true,id,"代码审查未完成：模型调用或结果解析失败，请查看审查诊断并重新发起。",artifact,null);
        int count=data.has("issues") && data.get("issues").isJsonArray()?data.getAsJsonArray("issues").size():0;
        return new AgentWorkspaceTools.Result(true,false,id,"代码审查已完成，发现 "+count+" 项代码问题；请查看证据与建议。审查完成不代表代码已修复。",artifact,null);
    }
    private JsonObject request(String path,Map<String,Object> body) {
        try {
            var builder=HttpRequest.newBuilder(URI.create(url+path)).timeout(Duration.ofSeconds(30));
            if(body==null)builder.GET();else builder.header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(canonical(body)));
            var response=http.send(builder.build(),HttpResponse.BodyHandlers.ofString());
            require(response.statusCode()/100==2,"审查服务请求失败：HTTP "+response.statusCode());
            var root=JsonParser.parseString(response.body()).getAsJsonObject();
            require(root.has("success") && root.get("success").getAsBoolean(),root.has("message")?root.get("message").getAsString():"审查服务未完成请求");
            require(root.has("data") && root.get("data").isJsonObject(),"审查服务响应缺少数据");return root.getAsJsonObject("data");
        } catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException("审查查询已中断",e);}
        catch(java.io.IOException e){throw new IllegalStateException("审查服务暂不可用，请稍后继续原任务",e);}
    }
}
