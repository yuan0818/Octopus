package io.yuan.octopus.scenario.testing;

import org.junit.jupiter.api.Test;
import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DraftInspectionTest {
    @Test void reportsIndependentBrokenTestPointsWithoutRunningAnythingOrWeakeningConfirmation() {
        var store=mock(BusinessKnowledgeStore.class);
        when(store.operation(TestingFixtures.login().ref())).thenReturn(TestingFixtures.login());
        when(store.operation(TestingFixtures.verify().ref())).thenReturn(TestingFixtures.verify());
        var planner=new ScenarioPlanner(store,new IrValidator(new CapabilityRegistry()));var base=TestingFixtures.flow();
        var broken=new Flow(base.flowId(),base.revision(),base.name(),base.initialContext(),base.nodes(),base.dependencies(),base.stateModels(),List.of(
                new TestPoint("first","missing oracle",List.of("verify"),Map.of(),Map.of(),null),
                new TestPoint("second","missing call",List.of("absent"),Map.of(),Map.of(),null)));
        var result=planner.inspect(broken);assertFalse(result.valid());
        assertTrue(result.issues().stream().anyMatch(i->i.path().equals("testPoints[0]")));
        assertTrue(result.issues().stream().anyMatch(i->i.path().equals("testPoints[1]")));
        assertThrows(IllegalArgumentException.class,()->planner.validateFlow(broken));
        assertTrue(planner.inspect(base).valid());assertFalse(planner.inspect(null).valid());
    }
}
