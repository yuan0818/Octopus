package io.yuan.octopus.scenario.testing;
import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.sun.net.httpserver.HttpServer;
import com.google.gson.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;

class AgentCodeReviewTest {
    HttpServer server;RepositoryCatalogClient catalog;AgentCodeReview review;
    AtomicInteger posts=new AtomicInteger(),gets=new AtomicInteger();AtomicReference<JsonObject> submitted=new AtomicReference<>();
    String response="{\"sessionId\":\"review-1\",\"status\":\"PENDING\"}";
    @BeforeEach void start() throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/review",exchange->{
            if(exchange.getRequestMethod().equals("POST")){posts.incrementAndGet();submitted.set(JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)).getAsJsonObject());}else gets.incrementAndGet();
            byte[] bytes=("{\"success\":true,\"data\":"+response+"}").getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();
        });server.start();catalog=mock(RepositoryCatalogClient.class);
        when(catalog.scope("repo")).thenReturn(new RepositoryCatalogClient.Scope("repo","repo",null,List.of(new RepositoryCatalogClient.Module(11,"service","service","main",List.of("main")))));
        when(catalog.versions("repo","main")).thenReturn(List.of(new RepositoryCatalogClient.Version("a".repeat(40),List.of(11L),List.of())));
        review=new AgentCodeReview(catalog,"http://127.0.0.1:"+server.getAddress().getPort());
    }
    @AfterEach void stop(){server.stop(0);}
    Turn turn(long project) {var t=new Turn();t.goal="检查异步失败";t.context=new Context(new RepositoryPlanningContext.Scope("repo",List.of("service"),"main","a".repeat(40)),null,null,null,null,"test","model",null,null,new ReviewTarget(project,"demo.Controller","submit"));return t;}
    Task task(){var task=new Task();task.id="stable-agent-task";task.plan=new TaskPlan(Action.REVIEW_CODE,"检查异步失败","用户目标");return task;}
    @Test void submitsFixedScopeAndResumesSameReviewWithoutRunningBusinessRequests() {
        var turn=turn(11);turn.documents=List.of(new PlanningDocuments.Document("context.md",10,"要求检查失败状态"));var task=task();
        var pending=review.execute(turn,task);assertFalse(pending.done());assertEquals("review-1",pending.childId());
        var body=submitted.get();assertEquals("a".repeat(40),body.get("commitId").getAsString());assertEquals("demo.Controller",body.get("className").getAsString());assertEquals(task.id,body.get("requestId").getAsString());assertTrue(body.get("reviewFocus").getAsString().contains("要求检查失败状态"));
        task.childId=pending.childId();response="{\"sessionId\":\"review-1\",\"summary\":{\"status\":\"FAIL\"},\"issues\":[{\"severity\":\"HIGH\"}]}";
        var done=review.execute(turn,task);assertTrue(done.done());assertFalse(done.needsInput());assertEquals("REVIEW",done.artifact().kind());assertTrue(done.summary().contains("1 项"));assertEquals(1,posts.get());assertEquals(1,gets.get());
        assertTrue(canonical(done.artifact()).contains("HIGH"));
    }
    @Test void rejectsForeignOrUnindexedTargetsBeforeAnyReview() {
        assertThrows(IllegalArgumentException.class,()->review.execute(turn(99),task()));
        when(catalog.versions(anyString(),anyString())).thenReturn(List.of());
        assertThrows(IllegalArgumentException.class,()->review.execute(turn(11),task()));assertEquals(0,posts.get());
    }
    @Test void failedOrIncompleteReportsCannotCompleteTheTask() {
        var task=task();task.childId="review-1";response="{\"sessionId\":\"review-1\",\"status\":\"FAILED\",\"error\":\"源码读取失败\"}";
        var result=review.execute(turn(11),task);assertTrue(result.needsInput());assertTrue(result.summary().contains("源码读取失败"));
        response="{\"sessionId\":\"review-1\"}";assertThrows(IllegalArgumentException.class,()->review.execute(turn(11),task));assertEquals(0,posts.get());
        response="{\"sessionId\":\"review-1\",\"summary\":{\"status\":\"PARSING_FAILED\"},\"issues\":[{\"category\":\"SYSTEM\"}]}";
        result=review.execute(turn(11),task);assertTrue(result.needsInput());assertTrue(result.summary().contains("未完成"));
    }
    @Test void reviewContextSurvivesNormalizationAndLegacyContextHashesRemainCompatible() {
        var c=turn(11).context;assertEquals(c.reviewTarget(),AgentWorkspaceService.normalize(c).reviewTarget());
        AgentWorkspaceService.validateBuiltinContext(BuiltinTask.REVIEW_CODE,c,null);
        var old=new Context(null,null,null,null,null,"test",null);assertFalse(canonical(old).contains("reviewTarget"));
        assertThrows(IllegalArgumentException.class,()->AgentWorkspaceService.validateBuiltinContext(BuiltinTask.REVIEW_CODE,old,null));
    }
}
