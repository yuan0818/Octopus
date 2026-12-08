package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.verification.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static org.junit.jupiter.api.Assertions.*;

class DatastoreResponseCoverageTest {
    Operation op(Map<String,Object> properties) {
        return new Operation("get","v1","p","m","GET","/orders/{id}",Map.of(),Map.of(),Map.of("200",Map.of("type","object","properties",properties)),List.of(),new Source("MANUAL","fixture","fixture"),List.of("http","json"),null);
    }
    ApiTestPlanningService.Item item(boolean compare) {
        var p=DatastoreChecksTest.check("SQL","order.id");
        p=new VerificationPlan(p.kind(),p.connection(),p.description(),p.sql(),null,null,new VerificationPlan.Expectation("$.rows[0].status","EQ",new VerificationPlan.Value("response","api.status")),1000);
        var checks=compare?List.of(new CaseDesign.Check("dbStatus",DatastoreChecks.KIND,null,TestingJson.canonical(p))):List.<CaseDesign.Check>of();
        return new ApiTestPlanningService.Item("one","complete response","NORMAL",List.of(),List.of(),List.of(),List.of("source"),"API",List.of(),new CaseDesign(List.of(new CaseDesign.Call("get","get",List.of(),List.of(new Output("api.status","$.body.status","string",false)),200,checks,List.of("source")))));
    }
    @Test void completeResponseIntentDoesNotForceUnrelatedApiTestsIntoDatastoreChecks() {
        assertTrue(DatastoreDesign.completeResponseRequested("API 与 SQL、Redis 数据一致性，覆盖完整返回体"));
        assertTrue(DatastoreDesign.completeResponseRequested("verify full response consistency"));
        assertFalse(DatastoreDesign.completeResponseRequested("验证健康检查接口和未授权访问"));
        assertFalse(DatastoreResponseCoverage.inspect(item(false),Map.of("get",op(Map.of("status",Map.of("type","string")))),false).fields().iterator().hasNext());
    }
    @Test void unselectedFieldCannotDisappearAndRemovingAllChecksCannotBypassGate() {
        var op=op(Map.of("status",Map.of("type","string"),"amount",Map.of("type","number")));
        var report=DatastoreResponseCoverage.inspect(item(true),Map.of("get",op),true);
        assertFalse(report.complete());assertEquals(2,report.fields().size());
        assertFalse(DatastoreResponseCoverage.unsupported(report),"普通漏字段应修复计划，不能伪装执行器缺口");
        assertEquals("DATASTORE",report.fields().stream().filter(f->f.path().equals("$.status")).findFirst().orElseThrow().state());
        assertTrue(assertThrows(IllegalArgumentException.class,()->DatastoreResponseCoverage.validate(report)).getMessage().contains("$.amount"));
        assertFalse(DatastoreResponseCoverage.inspect(item(false),Map.of("get",op),true).complete());
    }
    @Test void allSupportedFieldsAreCoveredButNullableArraysAndDynamicObjectsAreExplicitGaps() {
        assertTrue(DatastoreResponseCoverage.inspect(item(true),Map.of("get",op(Map.of("status",Map.of("type","string")))),true).complete());
        var operation=op(Map.of("status",Map.of("type","string","nullable",true),"items",Map.of("type","array","items",Map.of("type","object","properties",Map.of("id",Map.of("type","integer"))))));
        var report=DatastoreResponseCoverage.inspect(item(true),Map.of("get",operation),true);
        assertFalse(report.complete());assertEquals(Set.of("$.status","$.items","$.items[*].id"),report.fields().stream().map(DatastoreResponseCoverage.Entry::path).collect(java.util.stream.Collectors.toSet()));
        assertTrue(report.fields().stream().allMatch(f->f.state().equals("GAP")));
        assertFalse(DatastoreResponseCoverage.unsupported(report),"完整响应能力已支持这些类型，旧标量计划应修复而非标工具缺口");
        assertNull(DatastoreResponseCoverage.contractLimits(item(true),Map.of("get",operation),true),"nullable/arrays now have a full-response execution capability");
        assertNull(DatastoreResponseCoverage.contractLimits(item(true),Map.of("get",op(Map.of("status",Map.of("type","string")))),true));
        var blocked=DatastoreResponseCoverage.blocked(item(true),report);
        assertNull(blocked.execution());assertEquals(3,blocked.gaps().size());
        assertTrue(blocked.gaps().stream().allMatch(g->g.kind().equals("SOURCE_CONTINUATION")));
        assertEquals(item(true).evidenceIds(),blocked.evidenceIds());
    }
    record ActualFixture(Operation operation,List<Output> outputs,List<CaseDesign.Check> checks) {}
    @Test void actualOctopusTwoFieldCaseIsRejectedAgainstTheWholeResponseContract() throws Exception {
        ActualFixture fixture;
        try(var stream=getClass().getResourceAsStream("/datastore/task-response-coverage.json")) {
            fixture=TestingJson.read(new String(stream.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8),ActualFixture.class);
        }
        var call=new CaseDesign.Call("get",fixture.operation().ref(),List.of(),fixture.outputs(),200,fixture.checks(),List.of("source"));
        var item=new ApiTestPlanningService.Item("actual-octopus","完整响应","NORMAL",List.of(),List.of(),List.of(),List.of("source"),"API",List.of(),new CaseDesign(List.of(call)));
        var report=DatastoreResponseCoverage.inspect(item,Map.of(fixture.operation().ref(),fixture.operation()),true);
        assertFalse(report.complete());
        assertTrue(report.fields().stream().anyMatch(f->f.path().equals("$.data.steps[*].taskId") && f.state().equals("GAP")));
        assertTrue(report.fields().stream().anyMatch(f->f.path().equals("$.data.repoConfigId") && f.state().equals("GAP")));
        assertThrows(IllegalArgumentException.class,()->DatastoreResponseCoverage.validate(report));
        System.out.println("ACTUAL_RESPONSE_COVERAGE="+TestingJson.canonical(report));
    }
    @Test void aBusinessFieldNamedSuccessIsNotAutomaticallyTreatedAsAnEnvelope() {
        var operation=op(Map.of("success",Map.of("type","boolean")));
        var report=DatastoreResponseCoverage.inspect(item(false),Map.of("get",operation),true);
        assertFalse(report.complete());assertTrue(report.fields().getFirst().reason().contains("存储"));
    }
    @Test void countAndExistsDoNotCoverBusinessFieldsAndContractReferencesCannotBeSilentlySkipped() {
        var op=op(Map.of("status",Map.of("type","string"),"details",Map.of("$ref","#/components/schemas/Details")));
        var report=DatastoreResponseCoverage.inspect(item(false),Map.of("get",op),true);
        assertEquals(2,report.fields().size());assertTrue(report.fields().stream().allMatch(f->f.state().equals("GAP")));
    }
}
