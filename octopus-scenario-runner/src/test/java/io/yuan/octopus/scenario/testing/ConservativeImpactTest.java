package io.yuan.octopus.scenario.testing;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;

class ConservativeImpactTest {
    @Test void gatewayConfigurationWithoutAnEntryPathSelectsOnlyBoundModuleCases() throws Exception {
        var store=mock(BusinessKnowledgeStore.class);var op=PrecisionTestAssessmentTest.operation(PrecisionTestAssessmentTest.TARGET);
        var local=PrecisionTestAssessmentTest.flow(PrecisionTestAssessmentTest.design("JSON_CONTAINS","$.data[*].projectId","8"));
        var foreignOp=new Operation("foreign","v1",op.system(),op.service(),op.method(),op.path(),op.inputs(),op.requestSchema(),op.responseSchema(),List.of(new Implementation(2,"other","foreign","Other.list()")),op.source(),op.requiresCapabilities(),null);
        var node=local.nodes().getFirst();var foreignNode=new FlowNode(node.id(),node.label(),foreignOp.ref(),node.inputs(),node.outputs(),node.states(),0);
        var foreign=new Flow("foreign",1,"foreign",local.initialContext(),List.of(foreignNode),List.of(),List.of(),local.testPoints());
        when(store.operations()).thenReturn(List.of(op,foreignOp));when(store.operation(op.ref())).thenReturn(op);when(store.operation(foreignOp.ref())).thenReturn(foreignOp);
        when(store.flows()).thenReturn(List.of(new FlowRevision(local,hash(local),"CONFIRMED","qa","now"),new FlowRevision(foreign,hash(foreign),"CONFIRMED","qa","now")));
        when(store.saveImpact(any())).thenReturn("e".repeat(64));
        var http=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        http.createContext("/api/query/business-test-impact",exchange->{var body=canonical(Map.of("data",Map.of("coverage","PARTIAL","projectIds",List.of(1),"branch","main","evidence",List.of(),"warnings",List.of("NO_ENTRY_PATH:Filter.java"),"changedFiles",List.of(Map.of("path","gateway/filters.yml"))))).getBytes(java.nio.charset.StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();});http.start();
        try {
            var result=new BusinessTestImpactBridge(store,"http://127.0.0.1:"+http.getAddress().getPort()).analyze(Map.of());
            assertEquals(1,result.testPoints().size());var point=result.testPoints().getFirst();assertEquals(local.flowId(),point.flowId());
            assertTrue(point.reason().startsWith("CONSERVATIVE:"));assertTrue(point.evidenceRefs().isEmpty(),"no fabricated graph witness");
            assertEquals(List.of("list"),point.affectedNodes());
        }finally {http.stop(0);}
    }
}
