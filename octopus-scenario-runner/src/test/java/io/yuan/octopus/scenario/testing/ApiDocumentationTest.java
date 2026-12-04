package io.yuan.octopus.scenario.testing;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import java.util.*;

class ApiDocumentationTest {
    @Test void exportSeparatesBodyPresenceFromConditionalFieldRequirementsAndRetainsUnboundFields() {
        var base=TestingFixtures.login();
        for(boolean bodyRequired:List.of(false,true)) {
            var request=new LinkedHashMap<String,Object>(); request.put("type","object");
            request.put("x-octopus-request-body-required",bodyRequired);
            request.put("properties",Map.of("name",Map.of("type","string","maxLength",64),"extension",Map.of("x-octopus-unresolved",true)));
            request.put("required",List.of("name"));
            var op=new Operation(base.operationId(),base.revision(),base.system(),base.service(),base.method(),base.path(),
                    Map.of("body.name",new Port("body","name","string",false,null)),request,base.responseSchema(),base.implementations(),base.source(),base.requiresCapabilities(),base.securityProfile());
            var doc=ApiDocumentationService.exportContracts("body",List.of(op));
            var paths=(Map<?,?>)doc.openApi().get("paths");var item=(Map<?,?>)((Map<?,?>)paths.get(op.path())).get(op.method().toLowerCase(Locale.ROOT));
            var body=(Map<?,?>)item.get("requestBody");assertEquals(bodyRequired,body.get("required"));
            var content=(Map<?,?>)body.get("content");var schema=(Map<?,?>)((Map<?,?>)content.get("application/json")).get("schema");
            assertEquals(List.of("name"),schema.get("required"));
            assertTrue(((Map<?,?>)schema.get("properties")).containsKey("extension"));
        }
    }
    @Test void documentRetainsPinnedProvenanceAndCanBeImportedWithinTheSupportedSubset() {
        var operation=TestingFixtures.login();
        var document=ApiDocumentationService.exportContracts("Auth",List.of(operation));
        assertEquals("3.1.0",document.openApi().get("openapi"));
        assertTrue(TestingJson.canonical(document.openApi()).contains("x-octopus-revision"));
        var imported=new ApiKnowledgeImporter(new IrValidator(new CapabilityRegistry())).openApi(
                new ApiKnowledgeImporter.ImportRequest(operation.system(),operation.service(),document.openApi(),Map.of()));
        assertEquals(operation.path(),imported.getFirst().path());assertEquals(operation.responseSchema(),imported.getFirst().responseSchema());
        assertFalse(TestingJson.canonical(document).contains("baseUrl"));
    }
    @Test void exportCannotSilentlyCollapseTwoRevisionsOfTheSameRoute() {
        assertThrows(IllegalArgumentException.class,()->ApiDocumentationService.exportContracts("Auth",List.of(TestingFixtures.login(),TestingFixtures.login())));
    }
    @Test void exportingAnAuthorizationParameterPreservesItsExplicitPrefix() {
        var op=TestingFixtures.verify();var document=ApiDocumentationService.exportContracts("Auth",List.of(op));
        var imported=new ApiKnowledgeImporter(new IrValidator(new CapabilityRegistry())).openApi(new ApiKnowledgeImporter.ImportRequest(op.system(),op.service(),document.openApi(),Map.of()));
        assertEquals("Bearer ",imported.getFirst().inputs().get("header.Authorization").prefix());
    }
}
