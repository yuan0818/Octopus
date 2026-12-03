package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.ProjectContextService.*;
import static io.yuan.octopus.scenario.testing.VariableGroupService.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.dao.OptimisticLockingFailureException;

class VariableGroupServiceTest {
    final Map<String,ProjectContext> contexts=new HashMap<>();final Map<String,EnvironmentVariableGroup> rows=new HashMap<>();
    final ProjectContextRepository repository=mock(ProjectContextRepository.class);
    final EnvironmentVariableGroupRepository groups=mock(EnvironmentVariableGroupRepository.class);
    final RepositoryCatalogClient catalog=mock(RepositoryCatalogClient.class);
    final ContextCredentialCipher cipher=new ContextCredentialCipher("0123456789abcdef0123456789abcdef");
    final VariableGroupService service=new VariableGroupService(groups,repository,catalog,cipher);
    final ProjectContextService environment=new ProjectContextService(repository,catalog,cipher,service);
    @BeforeEach void setup() {
        when(repository.findById(anyString())).thenAnswer(i->Optional.ofNullable(contexts.get(i.getArgument(0))));
        when(repository.findAll()).thenAnswer(i->new ArrayList<>(contexts.values()));
        when(repository.findByRepositoryKey(anyString())).thenAnswer(i->contexts.values().stream().filter(r->r.repositoryKey.equals(i.getArgument(0))).toList());
        when(repository.saveAndFlush(any())).thenAnswer(i->{ProjectContext row=i.getArgument(0);row.version=row.version==null?0:row.version+1;contexts.put(row.id,row);return row;});
        when(groups.findById(anyString())).thenAnswer(i->Optional.ofNullable(rows.get(i.getArgument(0))));
        when(groups.lockById(anyString())).thenAnswer(i->Optional.ofNullable(rows.get(i.getArgument(0))));
        when(groups.findByWorkspaceIdOrderByNameAsc(anyString())).thenAnswer(i->rows.values().stream().filter(r->r.workspaceId.equals(i.getArgument(0))).toList());
        when(groups.saveAndFlush(any())).thenAnswer(i->{EnvironmentVariableGroup row=i.getArgument(0);row.version=row.version==null?0:row.version+1;rows.put(row.id,row);return row;});
        doAnswer(i->{rows.remove(((EnvironmentVariableGroup)i.getArgument(0)).id);return null;}).when(groups).delete(any());
    }
    EnvironmentVariable v(String key,String type,Object value) {return new EnvironmentVariable(key,type,value);}
    Group create(String name,String repo,EnvironmentVariable... values) {return service.save(new SaveGroup(null,null,repo,name,List.of(values)));}
    Definition definition(List<String> ids,EnvironmentVariable... own) {return new Definition("","","https://test.example.com",List.of(),List.of(own),ids);}
    Resolved save(String repo,String module,String env,List<String> ids,EnvironmentVariable... own) {
        var row=contexts.get(id(repo==null?"workspace:default":repo,module,env));Long version=row==null?null:row.version;
        return repo==null?environment.saveGlobal(new SaveGlobal(env,version,definition(ids,own),Map.of()))
            :environment.save(new Save(repo,module,env,version,definition(ids,own),Map.of()));
    }
    Object value(Resolved result,String key) {return result.effective().variables().stream().filter(v->v.key().equals(key)).findFirst().orElseThrow().value();}
    @Test void severalGroupsAreReusableOrderedAndEnvironmentSpecific() {
        var common=create("公共",null,v("tenant","string","common"),v("enabled","boolean",true));
        var accounts=create("账号","repo",v("tenant","string","account"),v("count","integer",0));
        var first=save("repo","","test",List.of(common.id(),accounts.id()));
        assertEquals("account",value(first,"tenant"));assertEquals(0,((Number)value(first,"count")).intValue());
        assertTrue(first.variableOrigins().get("tenant").contains("账号"));
        assertEquals("common",value(save("repo","","staging",List.of(common.id())),"tenant"));
        assertTrue(environment.get("repo","","production").effective().variables().isEmpty());
        assertEquals("common",value(save("repo","","test",List.of(accounts.id(),common.id())),"tenant"));
        assertEquals(2,service.list("repo").stream().filter(g->g.id().equals(common.id())).findFirst().orElseThrow().bindings().size());
    }
    @Test void localAndModuleOverridesPreserveFalseZeroAndObjectValues() {
        var base=create("公共",null,v("enabled","boolean",true),v("options","object",Map.of("a",1)));
        save(null,"","test",List.of(base.id()));
        save("repo","","test",List.of(),v("enabled","boolean",false));
        var module=save("repo","api","test",List.of(),v("options","object",Map.of("count",0)));
        assertEquals(false,value(module,"enabled"));assertEquals("模块配置",module.variableOrigins().get("options"));
        assertEquals(1,((Map<?,?>)value(module,"options")).size());
    }
    @Test void updatesValidateAllBoundEnvironmentsAndDescendantsBeforeChangingStoredValues() {
        var group=create("账号","repo",v("tenant","string","old"));
        save("repo","","test",List.of(group.id()));save("repo","","staging",List.of(group.id()));
        save("repo","api","test",List.of(),v("tenant","string","module"));
        assertThrows(IllegalArgumentException.class,()->service.save(new SaveGroup(group.id(),group.version(),"repo","账号",List.of(v("tenant","integer",2)))));
        assertEquals("old",value(environment.get("repo","","staging"),"tenant"));
        service.save(new SaveGroup(group.id(),group.version(),"repo","账号",List.of(v("tenant","string","new"))));
        assertEquals("new",value(environment.get("repo","","test"),"tenant"));
        assertEquals("new",value(environment.get("repo","","staging"),"tenant"));
        assertEquals("module",value(environment.get("repo","api","test"),"tenant"));
        assertThrows(OptimisticLockingFailureException.class,()->service.save(new SaveGroup(group.id(),group.version(),"repo","账号",group.variables())));
    }
    @Test void parentBindingChangesCannotBreakExistingDescendantOverrides() {
        var text=create("文本",null,v("tenant","string","text"));
        var numeric=create("数字",null,v("tenant","integer",1));
        save("repo","api","test",List.of(text.id()));
        assertThrows(IllegalArgumentException.class,()->save("repo","","test",List.of(numeric.id())));
        assertThrows(IllegalArgumentException.class,()->save(null,"","test",List.of(numeric.id())));
        assertTrue(environment.global("test").effective().variables().isEmpty());
        assertEquals("text",value(environment.get("repo","api","test"),"tenant"));
        assertEquals(1,((Number)value(save(null,"","staging",List.of(numeric.id())),"tenant")).intValue());
    }
    @Test void missingDuplicateForeignAndTypeConflictingBindingsAreRejected() {
        var one=create("数字","repo",v("count","integer",1));var two=create("文本","repo",v("count","string","one"));
        assertThrows(IllegalArgumentException.class,()->save("repo","","test",List.of(one.id(),two.id())));
        assertThrows(IllegalArgumentException.class,()->save("repo","","test",List.of(one.id(),one.id())));
        assertThrows(IllegalArgumentException.class,()->save("another","","test",List.of(one.id())));
        assertThrows(IllegalArgumentException.class,()->save("repo","","test",List.of(UUID.randomUUID().toString())));
        assertThrows(IllegalArgumentException.class,()->save(null,"","test",List.of(one.id())));
        rows.get(one.id()).workspaceId="another";
        assertThrows(IllegalArgumentException.class,()->save("repo","","test",List.of(one.id())));
        assertEquals(0,contexts.size());
    }
    @Test void deletionRequiresAllBindingsToBeRemovedAndChecksVersion() {
        var group=create("公共",null,v("tenant","string","x"));save(null,"","qa",List.of(group.id()));
        assertTrue(environment.environments(null).contains("qa"));
        assertThrows(IllegalArgumentException.class,()->service.delete(group.id(),group.version()));
        save(null,"","qa",List.of());
        assertThrows(OptimisticLockingFailureException.class,()->service.delete(group.id(),99L));
        service.delete(group.id(),group.version());assertFalse(rows.containsKey(group.id()));
    }
    @Test void groupValuesAreEncryptedAndOnlyNamesAndTypesReachModels() {
        var group=create("普通配置","repo",v("tenant","string","fixture-private-value"));
        assertFalse(rows.get(group.id()).variablesEncrypted.contains("fixture-private-value"));
        save("repo","","test",List.of(group.id()));
        String prompt=canonical(environment.modelContext("repo","","test"));assertTrue(prompt.contains("tenant"));assertFalse(prompt.contains("fixture-private-value"));
        assertTrue(read("{\"description\":\"\",\"businessRules\":\"\",\"baseUrl\":\"\",\"connections\":[]}",Definition.class).variableGroupIds().isEmpty());
    }
    @Test void realExecutionBindingsUseGroupsAndKeepAlreadyResolvedSnapshotsStable() {
        var group=create("运行参数","repo",v("tenant","string","first"));save("repo","","test",List.of(group.id()));
        var base=TestingFixtures.ir();
        var steps=base.steps().stream().map(s->s.id().equals("verify")?new Step(s.id(),s.operationRef(),Map.of("token",new TestingModel.Binding("environment",Map.of("key","tenant","repositoryKey","repo"))),s.outputs(),s.states(),s.assertions(),0):s).toList();
        var ir=new TestIR(base.irVersion(),base.scenarioId(),base.flowId(),base.flowRevision(),base.flowHash(),base.testPointId(),base.oracleHash(),base.initialContext(),base.operations(),base.stateModels(),steps,base.dependencies(),base.requiresCapabilities(),null,List.of());
        var resolver=new EnvironmentBindings(environment,catalog);var request=new ExecutionProfile(Map.of(),Map.of(),Map.of(),"test");
        var snapshot=resolver.resolve(ir,request);assertEquals("first",snapshot.callEnvironments().get("verify").inputs().get("token"));
        assertTrue(snapshot.callEnvironments().get("verify").origins().get("token").contains("运行参数"));
        service.save(new SaveGroup(group.id(),group.version(),"repo",group.name(),List.of(v("tenant","string","second"))));
        assertEquals("second",resolver.resolve(ir,request).callEnvironments().get("verify").inputs().get("token"));
        assertEquals("first",snapshot.callEnvironments().get("verify").inputs().get("token"));
    }
}
