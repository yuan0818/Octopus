package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.verification.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static org.junit.jupiter.api.Assertions.*;

class DatastoreBatchCompilationTest {
    private VerificationPlan response(VerificationPlan p,String path,String key) {
        return new VerificationPlan(p.kind(),p.connection(),p.description(),p.sql(),p.redis(),p.kafka(),
                new VerificationPlan.Expectation(path,"EQ",new VerificationPlan.Value("response",key)),p.timeoutMillis());
    }
    @Test void compileCombinesQueriesWithoutChangingReviewedChecksOrFlowHash() throws Exception {
        var sql=DatastoreDesignTest.plan("SQL","order.id");
        var otherSql=new VerificationPlan(sql.kind(),sql.connection(),"金额检查",new VerificationPlan.Sql("orders",List.of("amount"),false,sql.sql().where()),null,null,
                new VerificationPlan.Expectation("$.rows[0].amount","EQ",new VerificationPlan.Value("literal",42)),1000);
        var redis=DatastoreDesignTest.plan("REDIS","order.id");
        var otherRedis=new VerificationPlan(redis.kind(),redis.connection(),"缓存金额检查",null,redis.redis(),null,
                new VerificationPlan.Expectation("$.value.amount","EQ",new VerificationPlan.Value("literal",42)),1000);
        var plans=List.of(response(sql,"$.rows[0].status","api.status"),response(otherSql,"$.rows[0].amount","api.amount"),
                response(redis,"$.value.status","api.status"),response(otherRedis,"$.value.amount","api.amount"));
        var item=DatastoreDesignTest.item(plans);var original=item.execution().calls().getFirst();
        var outputs=new ArrayList<>(original.outputs());outputs.add(new Output("api.status","$.status","string",false));outputs.add(new Output("api.amount","$.amount","number",false));
        var call=new CaseDesign.Call(original.id(),original.operationRef(),original.inputs(),outputs,original.expectedStatus(),original.checks(),original.evidenceIds());
        var changed=new ApiTestPlanningService.Item(item.id(),item.title(),item.category(),item.preconditions(),item.steps(),item.expected(),item.evidenceIds(),item.automation(),item.missing(),new CaseDesign(List.of(call)));
        var flow=DesignedCaseCompiler.materialize(changed,Map.of(DatastoreDesignTest.operation().ref(),DatastoreDesignTest.operation()),"scope",DatastoreDesignTest.context());String frozen=canonical(flow);
        var ir=DatastoreDesignTest.compile(flow);var registry=new CapabilityRegistry();
        var compiled=new JmxCompiler(new IrValidator(registry),registry).compile(ir,new ExecutionProfile(Map.of("shop.orders",new Target("http://127.0.0.1:1")),Map.of(),Map.of(),"test"));
        assertEquals(frozen,canonical(flow));assertEquals(4,DatastoreChecks.of(ir.steps().getFirst()).size());
        var factory=javax.xml.parsers.DocumentBuilderFactory.newInstance();factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        var document=factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(compiled.jmx().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        var samplers=document.getElementsByTagName("JSR223Sampler");var batches=new ArrayList<com.google.gson.JsonObject>();
        for(int i=0;i<samplers.getLength();i++) {
            var sampler=(org.w3c.dom.Element)samplers.item(i);
            if(!sampler.getAttribute("testname").startsWith("verify:"))continue;
            var fields=sampler.getElementsByTagName("stringProp");
            for(int j=0;j<fields.getLength();j++) {
                var field=(org.w3c.dom.Element)fields.item(j);
                if(field.getAttribute("name").equals("parameters"))batches.add(com.google.gson.JsonParser.parseString(new String(Base64.getDecoder().decode(field.getTextContent()),java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject());
            }
        }
        assertEquals(2,batches.size());
        assertEquals(List.of("store0","store1"),batches.get(0).getAsJsonArray("checks").asList().stream().map(j->j.getAsJsonObject().get("id").getAsString()).toList());
        assertEquals(List.of("store2","store3"),batches.get(1).getAsJsonArray("checks").asList().stream().map(j->j.getAsJsonObject().get("id").getAsString()).toList());
    }
}
