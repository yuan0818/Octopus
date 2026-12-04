package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.infra.common.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkspaceCaseGenerationTest {
    final AgentCapability skill=BuiltinCapabilities.all().stream().filter(s->s.id().equals("GENERATE_CASES")).findFirst().orElseThrow();
    Turn turn(String environment) {
        var turn=new Turn();turn.goal="用户目标";turn.skill=skill;
        turn.context=new Context(new RepositoryPlanningContext.Scope("repo",List.of(),"main","a".repeat(40)),null,null,null,null,environment,null);
        return turn;
    }
    Plan plan(Action... actions) {
        return new Plan("VERIFY","生成用例",Arrays.stream(actions).map(a->new TaskPlan(a,"用户目标","依据")).toList(),List.of(),skill.id());
    }
    List<Action> actions(Session session,Turn turn,Plan proposal) {
        return WorkspaceSkillPolicy.plan(skill,WorkspaceCaseGeneration.arrange(session,turn,proposal)).tasks().stream().map(TaskPlan::action).toList();
    }
    @Test void newRepositoryGoalConnectsSourceDesignPlanningFillingGenerationAndValidation() {
        assertEquals(List.of(Action.GENERATE_API_DOCS,Action.DESIGN_CASES,Action.PLAN_FLOW,Action.FILL_FLOW,Action.GENERATE_CASES,Action.CHECK_FLOW),
                actions(new Session(),turn("test"),plan(Action.GENERATE_CASES)));
    }
    @Test void missingEnvironmentDoesNotStopDraftGeneration() {
        assertEquals(List.of(Action.GENERATE_API_DOCS,Action.DESIGN_CASES,Action.PLAN_FLOW,Action.GENERATE_CASES,Action.CHECK_FLOW),
                actions(new Session(),turn(null),plan(Action.FILL_FLOW,Action.GENERATE_CASES)));
        var session=new Session();session.baseline=TestingFixtures.flow();var turn=turn(null);
        turn.context=new Context(null,null,null,null,null,null,null);
        assertDoesNotThrow(()->WorkspaceSkillPolicy.context(skill,turn.context,session.baseline));
        assertEquals(List.of(Action.GENERATE_API_DOCS,Action.GENERATE_CASES,Action.CHECK_FLOW),actions(session,turn,plan(Action.FILL_FLOW,Action.GENERATE_CASES)));
    }
    @Test void coverageExpansionReusesStructureButExplicitEvolutionCanPlan() {
        var session=new Session();session.baseline=TestingFixtures.flow();
        assertEquals(List.of(Action.GENERATE_API_DOCS,Action.DESIGN_CASES,Action.GENERATE_CASES,Action.CHECK_FLOW),actions(session,turn("test"),plan(Action.GENERATE_CASES)));
        assertEquals(List.of(Action.GENERATE_API_DOCS,Action.DESIGN_CASES,Action.PLAN_FLOW,Action.FILL_FLOW,Action.GENERATE_CASES,Action.CHECK_FLOW),
                actions(session,turn("test"),plan(Action.PLAN_FLOW,Action.GENERATE_CASES)));
    }
    @Test void finalGenerationAndCheckCannotBeOmittedOrMovedBeforePreparation() {
        assertThrows(IllegalArgumentException.class,()->WorkspaceSkillPolicy.plan(skill,plan(Action.GENERATE_CASES,Action.CHECK_FLOW)));
        assertThrows(IllegalArgumentException.class,()->WorkspaceSkillPolicy.plan(skill,plan(Action.DESIGN_CASES,Action.GENERATE_API_DOCS,Action.GENERATE_CASES,Action.CHECK_FLOW)));
        assertThrows(IllegalArgumentException.class,()->WorkspaceSkillPolicy.plan(skill,plan(Action.DESIGN_CASES,Action.PLAN_FLOW)));
        assertThrows(IllegalArgumentException.class,()->WorkspaceSkillPolicy.plan(skill,plan(Action.GENERATE_CASES,Action.PLAN_FLOW,Action.CHECK_FLOW)));
        assertThrows(IllegalArgumentException.class,()->WorkspaceCaseGeneration.arrange(new Session(),turn("test"),plan(Action.RUN_SCENARIO)));
    }
    @Test void oldSnapshotsAreNotRewrittenAndLegacyIdsResolveToUnifiedCapability() {
        var old=new AgentCapability("GENERATE_CASES","生成用例","",6,"",List.of(),
                new AgentCapability.Contract("VERIFY","GENERATE_CASES",List.of("GENERATE_CASES"),List.of(),List.of(),List.of("CASES"),"旧规则",6));
        var turn=turn(null);turn.skill=old;var proposal=plan(Action.GENERATE_CASES);
        assertSame(proposal,WorkspaceCaseGeneration.arrange(new Session(),turn,proposal));
        assertDoesNotThrow(()->WorkspaceSkillPolicy.plan(old,proposal));
        for(String id:List.of("CREATE_FLOW","EVOLVE_FLOW","FILL_FLOW"))assertEquals("GENERATE_CASES",BuiltinCapabilities.canonicalId(id));
    }
}
