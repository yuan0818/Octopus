package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.verification.VerificationPlan;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.util.*;

class VerificationControllerTest {
    ProjectContextService contexts = mock(ProjectContextService.class);
    FlowModelClient model = mock(FlowModelClient.class);
    VerificationController controller = new VerificationController(contexts, model);
    DatastoreSchemaService schemas=mock(DatastoreSchemaService.class);
    VerificationController.Request request() {
        org.springframework.test.util.ReflectionTestUtils.setField(controller,"schemas",schemas);
        when(schemas.read(any(),anyString(),anyList())).thenAnswer(i->DatastoreSchemaServiceTest.fixture(i.getArgument(0),i.getArgument(1)));
        var definition = new ProjectContextService.Definition("订单业务", "支付后状态 PAID", "https://do-not-send.example.com",
                List.of(new ProjectContextService.Connection("connection", "订单库", "mysql", "private-db", 3306, "private-dbname", "orders(id,status)")));
        when(contexts.get("repo", "module", "test")).thenReturn(new ProjectContextService.Resolved(null, definition, Map.of(), false, true));
        return new VerificationController.Request(DatastoreChecksTest.check("SQL", "order.id").connection(), "test", "支付后状态为 PAID", Map.of("order.id", "string"), "default");
    }
    @Test void modelGetsOnlySchemaAndDeclarationsAndReturnsReviewedDraft() {
        var request = request();
        when(model.verification(anyString(), anyMap())).thenReturn(new FlowModelClient.Response(TestingJson.canonical(new VerificationController.Draft(DatastoreChecksTest.check("SQL", "order.id"), List.of(), List.of())), "actual-model"));
        var result = controller.suggest(request);
        var order=inOrder(schemas,model);order.verify(schemas).read(any(),eq("test"),anyList());order.verify(model).verification(anyString(),anyMap());
        assertEquals("actual-model", result.model()); assertTrue(result.preview().contains("WHERE `id` = ?"));
        var capture = ArgumentCaptor.forClass(Map.class); verify(model).verification(eq("default"), capture.capture());
        String sent = TestingJson.canonical(capture.getValue());
        assertFalse(sent.contains("private-db")); assertFalse(sent.contains("https://")); assertTrue(sent.contains("orders(id,status)"));
        verify(contexts, never()).runtimeConnection(any(), any(), any());
    }
    @Test void missingSchemaRemainsQuestionAndInventedVariableIsRejected() {
        var request = request();
        when(model.verification(anyString(), anyMap())).thenReturn(new FlowModelClient.Response("{\"plan\":null,\"questions\":[\"请补充订单表字段\"],\"assumptions\":[]}", "model"));
        assertNull(controller.suggest(request).plan());
        when(model.verification(anyString(), anyMap())).thenReturn(new FlowModelClient.Response(TestingJson.canonical(new VerificationController.Draft(DatastoreChecksTest.check("SQL", "invented.id"), List.of(), List.of())), "model"));
        assertThrows(IllegalArgumentException.class, () -> controller.suggest(request));
    }
    @Test void manualAndGeneratedCountQueriesCannotAssertResultRowCount() {
        var request = request();
        var original = DatastoreChecksTest.check("SQL", "order.id");
        var plan = new VerificationPlan(original.kind(), original.connection(), "本次订单恰好匹配一条",
                new VerificationPlan.Sql(original.sql().table(), List.of(), true, original.sql().where()), null, null,
                new VerificationPlan.Expectation("$.rowCount", "EQ", new VerificationPlan.Value("literal", 1)), 1000);
        var error = assertThrows(IllegalArgumentException.class, () -> controller.preview(new VerificationController.Preview(plan, "test")));
        assertTrue(error.getMessage().contains("$.rows[0].count"));
        when(model.verification(anyString(), anyMap())).thenReturn(new FlowModelClient.Response(
                TestingJson.canonical(new VerificationController.Draft(plan, List.of(), List.of())), "model"));
        error = assertThrows(IllegalArgumentException.class, () -> controller.suggest(request));
        assertTrue(error.getMessage().contains("$.rows[0].count"));
    }
    @Test void tableSelectionIsRequiredBeforeCallingModel() {
        var request=request();
        var definition=new ProjectContextService.Definition("订单","","",List.of(new ProjectContextService.Connection("connection","未说明结构","mysql","private-db",3306,"db","")));
        when(contexts.get("repo","module","test")).thenReturn(new ProjectContextService.Resolved(null,definition,Map.of(),false,true));
        var original=DatastoreSchemaServiceTest.fixture(request.source(),"test");
        when(schemas.read(any(),anyString(),anyList())).thenReturn(new DatastoreSchemaService.Snapshot(original.source(),"test","mysql",original.capturedAt(),original.availableTables(),List.of(),TestingJson.hash(List.of())));
        var result=controller.suggest(request);
        assertNull(result.plan());assertFalse(result.questions().isEmpty());verifyNoInteractions(model);
        verify(contexts,never()).runtimeConnection(any(),any(),any());
    }
    @Test void quotedCountExpectationRemainsRejectedWithoutCallingModelAgain() {
        var request=request();var original=DatastoreChecksTest.check("SQL","order.id");
        var plan=new VerificationPlan("SQL",original.connection(),"当前订单恰好一条",
                new VerificationPlan.Sql("orders",List.of(),true,original.sql().where()),null,null,
                new VerificationPlan.Expectation("$.rows[0].count","EQ",new VerificationPlan.Value("literal","1")),1000);
        when(model.verification(anyString(),anyMap())).thenReturn(new FlowModelClient.Response(TestingJson.canonical(new VerificationController.Draft(plan,List.of(),List.of())),"fixture"));
        assertThrows(IllegalArgumentException.class,()->controller.suggest(request));
        verify(model,times(1)).verification(anyString(),anyMap());
        verify(contexts,never()).runtimeConnection(any(),any(),any());
    }
    @Test void failedDdlReadStopsBeforeModelGeneration() {
        var request=request();
        when(schemas.read(any(),anyString(),anyList())).thenThrow(new IllegalArgumentException("DDL 读取失败"));
        assertThrows(IllegalArgumentException.class,()->controller.suggest(request));verifyNoInteractions(model);
    }
    @Test void generatedSqlCannotSmuggleIgnoredQueryOrForeignConnection() {
        var request=request();var plan=DatastoreChecksTest.check("SQL","order.id");
        String json=TestingJson.canonical(new VerificationController.Draft(plan,List.of(),List.of()));
        when(model.verification(anyString(),anyMap())).thenReturn(new FlowModelClient.Response(json.replace("\"table\":\"orders\"","\"table\":\"orders\",\"query\":\"DELETE FROM orders\""),"model"));
        assertThrows(IllegalArgumentException.class,()->controller.suggest(request));
        when(model.verification(anyString(),anyMap())).thenReturn(new FlowModelClient.Response(json.replace("\"repositoryKey\":\"repo\"","\"repositoryKey\":\"foreign\""),"model"));
        assertThrows(IllegalArgumentException.class,()->controller.suggest(request));
    }
}
