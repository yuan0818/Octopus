package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.infra.common.SourceExploration.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;

class ApiDocumentationExplorationTest {
    final RepositoryCatalogClient catalog=mock(RepositoryCatalogClient.class);
    final FlowModelClient model=mock(FlowModelClient.class);
    final String version="a".repeat(40);
    final RepositoryPlanningContext.Scope scope=new RepositoryPlanningContext.Scope("repo",List.of("api"),"main",version);
    final TestingModel.Operation operation=CodeOperationFactory.create(new RepositoryCatalogClient.Endpoint(1,"main",version,"Api.get():String","GET","/orders"),"app","api");
    final String file="gateway/Policy.kt";
    final RepositoryCatalogClient.SourceEvidence evidence=new RepositoryCatalogClient.SourceEvidence("gateway-source",2,version,file,401,403,"SOURCE_LINES","class Policy : GlobalFilter { /* validate X-Signature */ }",false);
    void setup() {
        when(catalog.inventory("repo","main",version,null)).thenReturn(new RepositoryCatalogClient.Inventory("repo","repo","main",version,null,
                List.of(new RepositoryCatalogClient.Module(1,"api","api","main",List.of("main")),new RepositoryCatalogClient.Module(2,"gateway","gateway","main",List.of("main"))),List.of("api/Api.java",file),List.of()));
        when(catalog.explore(eq(scope),eq("tree"),any(),eq(Tree.class))).thenReturn(new Tree(version,"",List.of(new Entry("gateway","DIRECTORY")),2,null,false));
        when(catalog.explore(eq(scope),eq("file"),any(),eq(RepositoryCatalogClient.FileRead.class))).thenReturn(new RepositoryCatalogClient.FileRead(
                new File(version,file,"OK",401,403,403,null,evidence.text(),false,List.of()),evidence));
    }
    FlowModelClient.Response response(ApiDocumentationExploration.Decision decision){return new FlowModelClient.Response(canonical(decision),"fixture");}
    ApiDocumentationExploration.Decision done(String source) {return new ApiDocumentationExploration.Decision("DONE",null,"已读取关联 Gateway 规则",
            List.of(new ApiDocumentationExploration.Finding("签名 Header","读取 X-Signature","仅对匹配路由且过滤器启用时适用",List.of(operation.ref()),List.of(source))),List.of());}
    @Test void documentsCrossModuleRulesWithEvidenceAndTheirConditionsWithoutChangingContract() {
        setup();var tree=new ApiDocumentationExploration.Decision("LIST_TREE",Options.root(),"发现模块",null,null);
        var read=new ApiDocumentationExploration.Decision("READ_FILE",new Options(file,null,null,null,null,null,null,null,null,401,403),"验证过滤器",null,null);
        when(model.apiDocumentationPlan(any(),anyMap(),any())).thenReturn(response(tree),response(read),response(done(evidence.id())));
        var report=new ApiDocumentationExploration(catalog,model).investigate(scope,List.of(operation),"生成订单 API 文档",null);
        assertEquals("COMPLETE",report.state());assertEquals(List.of(evidence),report.sources());assertEquals(List.of("LIST_TREE","READ_FILE"),report.reads().stream().map(ApiTestPlanningService.ReadEvent::action).toList());
        assertEquals(List.of(operation.ref()),report.findings().getFirst().operationRefs());assertTrue(report.findings().getFirst().condition().contains("匹配路由"));
        assertNull(operation.requestSchema());verify(catalog).explore(eq(scope),eq("file"),eq(read.exploration()),eq(RepositoryCatalogClient.FileRead.class));
        reset(model);when(model.apiDocumentationPlan(any(),anyMap(),any())).thenReturn(response(done(evidence.id())));
        var resumed=new ApiDocumentationExploration(catalog,model).investigate(scope,List.of(operation),"文档",null,r->{},TestingJson.read(canonical(report),ApiDocumentationExploration.Report.class));
        assertEquals("COMPLETE",resumed.state());verify(catalog,times(1)).explore(eq(scope),eq("file"),any(),eq(RepositoryCatalogClient.FileRead.class));
    }
    @Test void rejectsSearchOnlyOrInventedEvidenceAndDoesNotClaimCompleteOnModelFailure() {
        setup();when(model.apiDocumentationPlan(any(),anyMap(),any())).thenReturn(response(done("invented")));
        var report=new ApiDocumentationExploration(catalog,model).investigate(scope,List.of(operation),"文档",null);
        assertEquals("PARTIAL",report.state());assertTrue(report.findings().isEmpty());assertFalse(report.questions().isEmpty());
        reset(model);when(model.apiDocumentationPlan(any(),anyMap(),any())).thenThrow(new FlowFailure(FlowFailure.Code.MODEL_TIMEOUT));
        report=new ApiDocumentationExploration(catalog,model).investigate(scope,List.of(operation),"文档",null);assertEquals("PARTIAL",report.state());
    }
    @Test void preventsMixingOtherCommitEvenWhenPathAndEvidenceIdMatch() {
        setup();when(catalog.explore(eq(scope),eq("tree"),any(),eq(Tree.class))).thenReturn(new Tree("b".repeat(40),"",List.of(),0,null,false));
        when(model.apiDocumentationPlan(any(),anyMap(),any())).thenReturn(response(new ApiDocumentationExploration.Decision("LIST_TREE",Options.root(),"list",null,null)));
        var report=new ApiDocumentationExploration(catalog,model).investigate(scope,List.of(operation),"文档",null);
        assertEquals("PARTIAL",report.state());assertTrue(report.sources().isEmpty());assertTrue(report.questions().getFirst().contains("版本"));
    }
    @Test void legacyReadEventSerializationKeepsExistingEvidenceHashes() {
        var event=read("{\"action\":\"READ_API\",\"targets\":[\"GET /test\"],\"sourceCount\":1}",ApiTestPlanningService.ReadEvent.class);
        assertEquals(canonical(Map.of("action","READ_API","targets",List.of("GET /test"),"sourceCount",1)),canonical(event));
    }
}
