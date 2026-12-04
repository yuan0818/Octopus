package io.yuan.octopus.service;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class RepositoryExplorationServiceTest {
    @Test void readsMethodsBeyondTruncatedPreviewWithVersionedCoordinatesAndAllOverloads() {
        var scopes=mock(RepositoryScopeService.class);var source=mock(GitMethodSourceClient.class);String commit="c".repeat(40);
        var module=new RepositoryScopeService.Module(1L,"app","app","main",List.of("main"));
        when(scopes.scopes()).thenReturn(List.of(new RepositoryScopeService.Scope("repo","Example","/repo",List.of(module))));
        when(scopes.versions("repo","main",null)).thenReturn(List.of(new RepositoryScopeService.Version(commit,List.of(1L),List.of())));
        when(source.tree(1L,commit)).thenReturn(List.of("app/LargeService.java"));
        StringBuilder code=new StringBuilder("class LargeService {\n");
        for(int i=0;i<600;i++)code.append("void filler"+i+"(){ work(); }\n");
        code.append("void finish(){ task.setStatus(\"COMPLETED\"); String password=\"private-fixture\"; }\n");
        code.append("void finish(int id){ task.setStatus(\"FAILED\"); }\n");
        code.append("static final int MAX_DEPTH=30;\nint normalize(int depth){ return Math.min(depth,MAX_DEPTH); }\n}\n");
        when(source.fetchBatch(eq(1L),eq(commit),anyList())).thenReturn(List.of(code.toString()));
        var service=new RepositoryExplorationService(scopes,source);
        var preview=service.read(new RepositoryExplorationService.ReadRequest("repo","main",commit,null,List.of("app/LargeService.java")));
        assertTrue(preview.getFirst().truncated());assertFalse(preview.getFirst().text().contains("COMPLETED"));
        var methods=service.readMethods(new RepositoryExplorationService.MethodRequest("repo","main",commit,List.of("app/LargeService.java#finish")));
        assertEquals(2,methods.size());assertEquals(602,methods.getFirst().lineStart());assertEquals(603,methods.getLast().lineStart());
        assertNotEquals(methods.getFirst().id(),methods.getLast().id());assertNotEquals(preview.getFirst().id(),methods.getFirst().id());
        assertTrue(methods.getFirst().text().contains("COMPLETED"));assertFalse(methods.getFirst().text().contains("private-fixture"));
        assertFalse(methods.getFirst().truncated());assertEquals("METHOD_CODE",methods.getFirst().kind());assertEquals(commit,methods.getFirst().commitId());
        var limits=service.readMethods(new RepositoryExplorationService.MethodRequest("repo","main",commit,List.of("app/LargeService.java#normalize")));
        assertTrue(limits.stream().anyMatch(e->e.kind().equals("FIELD_CODE") && e.text().contains("MAX_DEPTH = 30")));
        for(String target:List.of("../LargeService.java#finish","app/Missing.java#finish","app/LargeService.java#missing"))
            assertThrows(IllegalArgumentException.class,()->service.readMethods(new RepositoryExplorationService.MethodRequest("repo","main",commit,List.of(target))));
    }
    @Test void rawExplorationReachesUnindexedModuleAndKeepsOriginalCoordinates() {
        var scopes=mock(RepositoryScopeService.class);var source=mock(GitMethodSourceClient.class);String commit="d".repeat(40);
        var api=new RepositoryScopeService.Module(1L,"api","api","main",List.of("main"));var gateway=new RepositoryScopeService.Module(2L,"gateway","gateway","main",List.of("main"));
        when(scopes.scopes()).thenReturn(List.of(new RepositoryScopeService.Scope("repo","Example","/repo",List.of(api,gateway))));
        when(scopes.versions("repo","main",null)).thenReturn(List.of(new RepositoryScopeService.Version(commit,List.of(1L),List.of(2L))));
        String file="gateway/src/Policy.kt";
        var options=new io.yuan.octopus.infra.common.SourceExploration.Options(file,null,null,null,null,null,null,null,null,4501,4503);
        var raw=new io.yuan.octopus.infra.common.SourceExploration.File(commit,file,"OK",4501,4503,4503,null,"class Policy : GlobalFilter",false,List.of());
        when(source.explore(eq("file"),any(),eq(io.yuan.octopus.infra.common.SourceExploration.File.class))).thenReturn(raw);
        var service=new RepositoryExplorationService(scopes,source);var request=new RepositoryExplorationService.ExploreRequest("repo","main",commit,options);var read=service.readFile(request);
        assertEquals(2L,read.evidence().projectId());assertEquals(4501,read.evidence().lineStart());assertEquals(raw.text(),read.evidence().text());assertEquals("SOURCE_LINES",read.evidence().kind());
        verify(source,never()).tree(anyLong(),anyString());verify(source,never()).fetchBatch(anyLong(),anyString(),anyList());
        assertThrows(IllegalArgumentException.class,()->service.readFile(new RepositoryExplorationService.ExploreRequest("repo","main","e".repeat(40),options)));
        when(source.explore(eq("file"),any(),eq(io.yuan.octopus.infra.common.SourceExploration.File.class))).thenReturn(new io.yuan.octopus.infra.common.SourceExploration.File("e".repeat(40),file,"OK",4501,4503,4503,null,raw.text(),false,List.of()));
        assertThrows(IllegalStateException.class,()->service.readFile(request));
    }
    @Test void propertiesAreReadableWithoutSelectingAnEnvironment() {
        var scopes=mock(RepositoryScopeService.class);var source=mock(GitMethodSourceClient.class);String commit="b".repeat(40);
        var module=new RepositoryScopeService.Module(1L,"app","app","main",List.of("main"));
        when(scopes.scopes()).thenReturn(List.of(new RepositoryScopeService.Scope("repo","Example","/repo",List.of(module))));
        when(scopes.versions("repo","main",null)).thenReturn(List.of(new RepositoryScopeService.Version(commit,List.of(1L),List.of())));
        when(source.tree(1L,commit)).thenReturn(List.of("app/application.properties"));
        when(source.fetchBatch(eq(1L),eq(commit),anyList())).thenReturn(List.of("spring.config.import=optional:nacos:base.yaml\npassword=private-fixture"));
        var service=new RepositoryExplorationService(scopes,source);var result=service.read(new RepositoryExplorationService.ReadRequest("repo","main",commit,null,List.of("app/application.properties")));
        assertEquals("CONFIG_SCHEMA",result.getFirst().kind());assertTrue(result.getFirst().text().contains("base.yaml"));assertFalse(result.getFirst().text().contains("private-fixture"));
    }
    @Test void readsModelSelectedOrdinaryClassAtPinnedCommitAndBlocksUnknownPaths() {
        var scopes=mock(RepositoryScopeService.class);var source=mock(GitMethodSourceClient.class);String commit="a".repeat(40);
        var module=new RepositoryScopeService.Module(1L,"billing","billing","main",List.of("main"));
        when(scopes.scopes()).thenReturn(List.of(new RepositoryScopeService.Scope("repo","Example","/repo",List.of(module))));
        when(scopes.versions("repo","main",null)).thenReturn(List.of(new RepositoryScopeService.Version(commit,List.of(1L),List.of())));
        when(source.tree(1L,commit)).thenReturn(List.of("billing/OrderPolicy.java","README.md","settings.yml"));
        when(source.fetchBatch(eq(1L),eq(commit),anyList())).thenReturn(List.of("class OrderPolicy { String password=\"private-fixture\"; boolean allowed(){return true;} }"));
        var service=new RepositoryExplorationService(scopes,source);var index=service.inventory("repo","main",commit,"test");
        assertEquals(3,index.files().size());verify(source,never()).fetchBatch(anyLong(),anyString(),anyList());
        var read=service.read(new RepositoryExplorationService.ReadRequest("repo","main",commit,"test",List.of("billing/OrderPolicy.java")));
        assertTrue(read.getFirst().text().contains("allowed"));assertFalse(read.getFirst().text().contains("private-fixture"));
        for(String path:List.of("../secret.java","/repo/billing/OrderPolicy.java","untracked.java"))assertThrows(IllegalArgumentException.class,()->service.read(new RepositoryExplorationService.ReadRequest("repo","main",commit,"test",List.of(path))));
        var unsupported=service.read(new RepositoryExplorationService.ReadRequest("repo","main",commit,"test",List.of("README.md")));
        assertEquals("UNSUPPORTED",unsupported.getFirst().kind());verify(source,times(1)).fetchBatch(anyLong(),anyString(),anyList());
    }
    @Test void configurationNamesAreAvailableWithoutSerializingCredentialValues() {
        var keys=RepositoryExplorationService.configurationKeys("payments:\n  database:\n    password: private-fixture\n    url: jdbc:private-fixture\n");
        assertTrue(keys.contains("payments.database.password"));assertFalse(String.join(" ",keys).contains("private-fixture"));
    }
}
