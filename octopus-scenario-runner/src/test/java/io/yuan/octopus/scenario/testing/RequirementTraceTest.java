package io.yuan.octopus.scenario.testing;

import java.util.*;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;

class RequirementTraceTest {
    static final RepositoryPlanningContext.Scope SCOPE=new RepositoryPlanningContext.Scope("repo:orders",List.of("orders"),"main","a".repeat(40));
    static final String OP="orders.get@1";
    static Requirements.Save create(){return new Requirements.Save(null,null,SCOPE.repositoryKey(),"订单状态","MANUAL","","","已支付订单应返回 PAID；取消订单应返回 CANCELLED。","ACTIVE",List.of(new Requirements.Clause("paid","已支付订单返回 PAID"),new Requirements.Clause("cancelled","取消订单返回 CANCELLED")),List.of(new Requirements.Link(SCOPE,OP,List.of("paid","cancelled"),"CONFIRMED","用户关联")));}
    static org.springframework.context.annotation.AnnotationConfigApplicationContext open(String db) throws Exception {
        var app=AgentWorkspaceTest.open(db);var jdbc=app.getBean(JdbcTemplate.class);
        try(var input=RequirementTraceTest.class.getResourceAsStream("/db/migrations/20261209_requirement_trace.sql")) {
            for(String sql:new String(input.readAllBytes(),StandardCharsets.UTF_8).split(";"))if(!sql.isBlank())jdbc.execute(sql);
        }
        app.registerBean(RequirementStore.class);return app;
    }
    static CaseDesign design(Requirements.Snapshot snapshot,String ref) {
        return new CaseDesign(List.of(new CaseDesign.Call("get",OP,List.of(),List.of(),200,List.of(new CaseDesign.Check("state","JSON_EQUALS","$.body.state","\"PAID\"")),List.of("S1"))),null,null,
            List.of(new RequirementTrace.Binding(ref,"get",List.of("state"),"核对支付状态","实现可能仍返回 PENDING")),snapshot);
    }
    @Test void versionsAndLinksPersistEncryptedAndDoNotLeakAcrossBranchesOrCommits() throws Exception {
        String db="requirements_"+UUID.randomUUID(),id;
        try(var app=open(db)) {
            var store=app.getBean(RequirementStore.class);var v=store.save(create());id=v.id();
            assertEquals(2,store.snapshot(SCOPE,Set.of(OP)).clauses().size());
            assertTrue(store.snapshot(new RepositoryPlanningContext.Scope(SCOPE.repositoryKey(),null,"other",SCOPE.commitId()),Set.of(OP)).clauses().isEmpty());
            assertTrue(store.snapshot(new RepositoryPlanningContext.Scope(SCOPE.repositoryKey(),null,"main","b".repeat(40)),Set.of(OP)).clauses().isEmpty());
            assertTrue(store.snapshot(SCOPE,Set.of("unrelated@1")).clauses().isEmpty());
            assertFalse(app.getBean(JdbcTemplate.class).queryForObject("select payload from business_requirement_version where requirement_id=?",String.class,id).contains("PAID"));
            var update=new Requirements.Save(id,1,v.repositoryKey(),v.title(),v.sourceType(),v.sourceKey(),v.sourceUrl(),"修改后的需求原文","ACTIVE",List.of(new Requirements.Clause("paid","已支付订单返回 COMPLETED")),List.of(new Requirements.Link(SCOPE,OP,List.of("paid"),"CONFIRMED","同一 API")));
            assertEquals(2,store.save(update).revision());assertThrows(IllegalArgumentException.class,()->store.save(update));
            assertEquals("已支付订单返回 PAID",store.get(id,1).clauses().getFirst().text());
        }
        try(var app=open(db)){assertEquals(2,app.getBean(RequirementStore.class).get(id,null).revision());}
    }
    @Test void frozenTraceKeepsOldExpectationAndRejectsForgedClauseAndApiBindings() throws Exception {
        try(var app=open("trace_"+UUID.randomUUID())) {
            var store=app.getBean(RequirementStore.class);var v=store.save(create());var snapshot=store.snapshot(SCOPE,Set.of(OP));
            var d=design(snapshot,snapshot.clauses().getFirst().ref());RequirementTrace.verify(store,d);
            assertThrows(IllegalArgumentException.class,()->RequirementTrace.validate(design(snapshot,"invented@1:paid")));
            var forged=new Requirements.ClauseEvidence(snapshot.clauses().getFirst().ref(),v.id(),1,v.title(),"paid","伪造的预期",v.sourceType(),v.sourceKey(),v.sourceUrl(),v.digest(),List.of(OP));
            assertThrows(IllegalArgumentException.class,()->RequirementTrace.verify(store,design(new Requirements.Snapshot(SCOPE,"LINKED",List.of(forged)),forged.ref())));
            var retired=new Requirements.Save(v.id(),1,v.repositoryKey(),v.title(),v.sourceType(),v.sourceKey(),v.sourceUrl(),v.originalText(),"RETIRED",v.clauses(),v.links());store.save(retired);
            assertTrue(store.snapshot(SCOPE,Set.of(OP)).clauses().isEmpty());RequirementTrace.verify(store,d);
            assertEquals("\"PAID\"",d.calls().getFirst().checks().getFirst().expectedJson());
        }
    }
    @Test void resultsRequireExactAssertionEvidenceAndShowUncoveredClauses() throws Exception {
        try(var app=open("report_"+UUID.randomUUID())) {
            var store=app.getBean(RequirementStore.class);store.save(create());var snapshot=store.snapshot(SCOPE,Set.of(OP));var d=design(snapshot,snapshot.clauses().getFirst().ref());
            assertEquals(List.of("NOT_RUN","NOT_COVERED"),RequirementTrace.report(d,List.of()).clauses().stream().map(RequirementTrace.Row::state).toList());
            var observed=new JmeterProcessExecutor.CheckEvidence("state","JSON_EQUALS","$.body.state","PAID","PENDING",true,"FAIL","different",null,null,null,null,null,null);
            var wrongCall=new JmeterProcessExecutor.Sample("step:other",false,"200",1,null,null,null,List.of(observed));
            assertEquals("NOT_RUN",RequirementTrace.report(d,List.of(wrongCall)).clauses().getFirst().state());
            var actual=new JmeterProcessExecutor.Sample("step:get",false,"200",1,null,null,null,List.of(observed));
            var report=RequirementTrace.report(d,List.of(actual));assertEquals("FAIL",report.state());assertEquals("NOT_COVERED",report.clauses().getLast().state());
            assertEquals("PENDING",report.clauses().getFirst().checks().getFirst().observations().getFirst().actual());
        }
    }
    @Test void absentRequirementsDoNotBlockLegacyDesignCompilation() {
        var item=DatastoreDesignTest.item(List.of());var operation=DatastoreDesignTest.operation();
        var linked=RequirementTrace.attach(item,Requirements.Snapshot.empty(SCOPE));
        var flow=DesignedCaseCompiler.materialize(linked,Map.of(operation.ref(),operation),"fixture");CaseDesign.validateTrace(flow);
        assertEquals("NOT_LINKED",RequirementTrace.report(flow.testPoints().getFirst().design().intent(),List.of()).state());
    }
    @Test void saveChecksRealApiScope() {
        var store=mock(RequirementStore.class);var repositories=mock(RepositoryPlanningContext.class);var model=mock(FlowModelClient.class);
        var service=new RequirementService(store,repositories,model,mock(BusinessKnowledgeStore.class));
        when(repositories.resolve(any(),anyString(),anySet())).thenReturn(new RepositoryPlanningContext.Resolved(List.of(),Map.of(),null));
        assertThrows(IllegalArgumentException.class,()->service.save(create()));verify(store,never()).save(any());
    }
    @Test void requirementStatusCanDisagreeWithContractWithoutLosingItsExpectationSource() {
        var item=DatastoreDesignTest.item(List.of());var op=DatastoreDesignTest.operation();var call=item.execution().calls().getFirst();
        var clause=new Requirements.ClauseEvidence("req@1:status","req",1,"响应约定","status","必须返回 201","MANUAL","","","digest",List.of(op.ref()));
        var intent=new CaseDesign(List.of(new CaseDesign.Call(call.id(),call.operationRef(),call.inputs(),call.outputs(),201,call.checks(),call.evidenceIds())),null,null,
            List.of(new RequirementTrace.Binding(clause.ref(),call.id(),List.of("status"),"验证需求的状态码","实现声明 200，需求期望 201")),new Requirements.Snapshot(SCOPE,"LINKED",List.of(clause)));
        var linked=new ApiTestPlanningService.Item(item.id(),item.title(),item.category(),item.preconditions(),item.steps(),item.expected(),item.evidenceIds(),item.automation(),item.missing(),intent,item.gaps());
        var flow=DesignedCaseCompiler.materialize(linked,Map.of(op.ref(),op),"fixture");CaseDesign.validateTrace(flow);
        var point=flow.testPoints().getFirst();
        assertEquals(201,point.design().expectedStatuses().get(call.id()));
        assertEquals("REQUIREMENT",point.generatedFrom().expectationSources().get(call.id()+"/status").type());
        assertEquals(clause.ref(),point.generatedFrom().expectationSources().get(call.id()+"/status").ref());
        assertEquals("NOT_RUN",RequirementTrace.report(point.design().intent(),List.of()).state());
    }
}
