package io.yuan.octopus.scenario.extension;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class VerificationCatalogTest {
    @Test void verificationToolsAreDiscoverableButNeverPretendToBePureRequestFunctions() {
        var catalog=new FunctionCatalogService(mock(ExtensionService.class),"unused","");
        assertTrue(catalog.search("完整响应", "RESPONSE_VERIFY",10).stream().anyMatch(t->t.name.equals("verify.response@1")));
        assertTrue(catalog.search("", "REQUEST_VALUE",50).stream().noneMatch(t->t.name.startsWith("verify.")));
        var description=catalog.describe("verify.response@1");
        assertEquals("OBSERVATION",description.get("determinism"));assertTrue(description.get("usage").toString().contains("prepare_verification"));
        assertTrue(catalog.markdown("verify.response@1").contains("prepare_verification"));
        assertThrows(IllegalArgumentException.class,()->catalog.tryCall("verify.response@1",Map.of()));
    }
}
