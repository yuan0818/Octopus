package io.yuan.octopus.review.skill;

import io.yuan.octopus.infra.common.*;
import io.yuan.octopus.review.entity.AgentSkill;
import io.yuan.octopus.review.repository.AgentSkillRepository;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** G5 方案 A：工作区任务只由代码定义，技能注册表只保存审查技能。 */
class WorkspaceSkillCatalogTest {
    AgentSkillRepository repository(Map<String,AgentSkill> rows) {
        var repo=mock(AgentSkillRepository.class);
        when(repo.findById(anyString())).thenAnswer(c->Optional.ofNullable(rows.get(c.getArgument(0))));
        when(repo.findAll()).thenAnswer(c->new ArrayList<>(rows.values()));
        when(repo.save(any())).thenAnswer(c->{AgentSkill e=c.getArgument(0);rows.put(e.getId(),e);return e;});return repo;
    }
    @Test void workspaceTasksComeFromCodeAndAreNeverStoredInTheRegistry() {
        var rows=new HashMap<String,AgentSkill>();var registry=new SkillRegistry(repository(rows));
        var catalog=new WorkspaceSkillCatalog(registry);catalog.seed();
        assertTrue(rows.isEmpty(),"seed must not write workspace tasks");
        assertEquals(BuiltinCapabilities.all().stream().sorted(Comparator.comparing(AgentCapability::id)).toList(),catalog.list());
        assertEquals(WorkspaceSkillCatalog.DEFAULT_INSTRUCTIONS,catalog.baseInstructions());
    }
    @Test void registryListsReviewSkillsInStableOrderAndNeverResolvesADisabledOne() {
        var registry=new SkillRegistry(repository(new HashMap<>()));
        registry.register(new Skill("security-review","安全","说明","prompt.security",null,"json",8192,true,"",List.of()));
        registry.register(new Skill("code-review","审查","说明","prompt.code",null,"json",8192,false,"",List.of()));
        assertEquals(List.of("code-review","security-review"),registry.getAllSkills().stream().map(Skill::getId).toList());
        assertThrows(IllegalArgumentException.class,()->registry.resolve("code-review"));
        assertEquals("security-review",registry.resolve(null).getId());
        registry.toggle("code-review");
        assertEquals("code-review",registry.resolve(null).getId());
        assertThrows(IllegalArgumentException.class,()->registry.register(new Skill("bad id","名称","说明",null,null,"json",1,true,"",List.of())));
    }
    @Test void blankLegacyPlaybooksAreFilledOnceWithoutChangingBindingsOrCustomContent() {
        var repo=repository(new HashMap<>());
        var registry=new SkillRegistry(repo);
        var existingRef=new SkillPackage.SkillReference("团队约定","保留已有参考内容","markdown");
        for (String id : BuiltinSkillContent.legacyIds()) {
            registry.register(new Skill(id,id,"原有说明","prompt."+id,null,"json",8192,false,
                    id.equals("security-review") ? "团队定制审查步骤" : "",List.of(existingRef)));
        }
        new WorkspaceSkillCatalog(registry).seed();
        for (String id : BuiltinSkillContent.legacyIds()) {
            var saved=registry.get(id);
            assertFalse(saved.isEnabled());
            assertEquals("prompt."+id,saved.getPromptTemplateId());
            assertEquals(8192,saved.getMaxTokens());
            assertTrue(saved.getReferences().contains(existingRef));
            if (id.equals("security-review")) {
                assertEquals("团队定制审查步骤",saved.getInstructions());
                assertEquals(1,saved.getReferences().size());
            } else {
                assertEquals(BuiltinSkillContent.instructions(id),saved.getInstructions());
                assertEquals(2,saved.getReferences().size());
                assertTrue(saved.enrichSystemPrompt("基础指令").contains(saved.getInstructions()));
            }
        }
        var restarted=new SkillRegistry(repo);restarted.init();
        new WorkspaceSkillCatalog(restarted).seed();
        assertEquals(registry.get("code-review").getReferences(),restarted.get("code-review").getReferences());
        assertEquals("团队定制审查步骤",restarted.get("security-review").getInstructions());
    }
    @Test void packagedPlaybooksReachWorkspaceGuidanceWithinRepositoryTaskBudget() {
        for (var definition : BuiltinCapabilities.all()) {
            assertFalse(definition.instructions().isBlank(),definition.id());
            assertFalse(definition.references().isEmpty(),definition.id());
            String guidance=definition.guidance("退款库存规则");
            assertTrue(guidance.contains(definition.references().getFirst().content()),definition.id());
            // Repository tools reserve 2,000 chars for the user's goal, plus criteria/headings.
            assertTrue(guidance.length()+definition.execution().acceptanceCriteria().length()<3800,definition.id());
        }
    }
    @Test void discoveryDoesNotExposeInstructionBodiesAndGuidanceStaysBounded() {
        var c=BuiltinCapabilities.all().getFirst();assertFalse(c.summary().containsKey("instructions"));assertFalse(c.summary().containsKey("references"));
        var refs=new ArrayList<AgentCapability.Reference>();for(int i=0;i<5;i++)refs.add(new AgentCapability.Reference("rule "+i,"x".repeat(50000),"markdown"));
        var large=new AgentCapability(c.id(),c.name(),c.description(),1,"start",refs,c.execution());
        assertTrue(large.guidance("rule 4").length()<=24000);assertTrue(large.guidance("rule 4").contains("rule 4"));
        assertTrue(large.guidance("rule 4").split("参考资料：",-1).length<=4);
    }
}
