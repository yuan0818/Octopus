package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.infra.common.SourceExploration.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;

class HarnessToolsTest {
    final String commit="a".repeat(40);
    final RepositoryPlanningContext.Scope scope=new RepositoryPlanningContext.Scope("repo",List.of("api"),"main",commit);
    @Test void batchesIndependentReadsAndRetainsSuccessWhenOneReadFails() {
        var catalog=mock(RepositoryCatalogClient.class);
        var source=new RepositoryCatalogClient.SourceEvidence("e1",2,commit,"gateway/Filter.java",1,1,"SOURCE_LINES","class Filter {}",false);
        var file=new Options(source.filePath(),null,null,null,null,null,null,null,null,1,1);
        when(catalog.explore(eq(scope),eq("file"),eq(file),eq(RepositoryCatalogClient.FileRead.class)))
                .thenReturn(new RepositoryCatalogClient.FileRead(new File(commit,source.filePath(),"OK",1,1,1,null,source.text(),false,List.of()),source));
        when(catalog.explore(eq(scope),eq("tree"),any(),eq(Tree.class))).thenThrow(new FlowFailure(FlowFailure.Code.CONTEXT_UNAVAILABLE));
        var calls=List.of(new Call("LIST_TREE",Options.root()),new Call("READ_FILE",file));
        var output=RepositoryExplorationTools.batch(catalog,scope,calls,2);
        assertEquals(List.of(source),output.sources());
        var result=GSON.toJsonTree(output.feedback()).getAsJsonObject();
        assertEquals("UNRESOLVED",result.getAsJsonArray("results").get(0).getAsJsonObject().getAsJsonObject("result").get("status").getAsString());
        var persisted=read(canonical(new ApiTestPlanningService.ReadEvent("BATCH",List.of("LIST_TREE:","READ_FILE:gateway/Filter.java"),1,null,output.feedback())),ApiTestPlanningService.ReadEvent.class);
        assertEquals(2,RepositoryExplorationTools.cost(persisted));
        assertThrows(IllegalArgumentException.class,()->RepositoryExplorationTools.batch(catalog,scope,calls,1));
        assertThrows(IllegalArgumentException.class,()->RepositoryExplorationTools.batch(catalog,scope,List.of(new Call("BATCH",Options.root())),4));
    }
    @Test void navigationWithMismatchedVersionIsFeedbackAndCannotBecomeEvidence() {
        var catalog=mock(RepositoryCatalogClient.class);
        when(catalog.explore(eq(scope),eq("symbols"),any(),eq(Lookup.class))).thenReturn(new Lookup("b".repeat(40),"SYMBOL",List.of(Map.of("path","gateway/X.java")),null,true,List.of()));
        var output=RepositoryExplorationTools.attempt(catalog,scope,"LOOKUP_SYMBOL",Options.root());
        assertTrue(output.sources().isEmpty());assertTrue(canonical(output.feedback()).contains("UNRESOLVED"));
        assertTrue(canonical(output.feedback()).contains("版本"));
    }
    @Test void tokenBudgetPrefersTargetedRecentEvidenceAndDoesNotMutateCheckpointText() {
        var old=new RepositoryCatalogClient.SourceEvidence("old",1,commit,"api/Large.java",1,4000,"REPOSITORY_CODE","宽泛源码".repeat(30000),true);
        var targeted=new RepositoryCatalogClient.SourceEvidence("target",2,commit,"gateway/Filter.java",800,805,"SOURCE_LINES","拒绝原因和启用条件".repeat(20),false);
        var context=new LinkedHashMap<String,Object>();context.put("contextTokenBudget",4096);context.put("sources",List.of(old,targeted));
        ApiTestPlanningService.fitContext(context);
        var compact=(List<RepositoryCatalogClient.SourceEvidence>)context.get("sources");
        assertEquals(targeted.text(),compact.getLast().text());assertTrue(compact.getFirst().truncated());
        assertTrue(compact.getFirst().text().length()<old.text().length());assertEquals(120000,old.text().length());
        assertTrue(ApiTestPlanningService.estimatedTokens(canonical(context))<=4096);
        assertEquals(800,((List<Map<String,Object>>)context.get("evidenceIndex")).getLast().get("startLine"));
    }
    @Test void manyEvidenceEnvelopesCannotCrowdOutTargetedReads() {
        var sources=new ArrayList<RepositoryCatalogClient.SourceEvidence>();
        for(int i=0;i<70;i++)sources.add(new RepositoryCatalogClient.SourceEvidence("e"+i,1,commit,
                "module/src/main/java/app/LongServiceName"+i+".java",1,4000,"REPOSITORY_CODE","code ".repeat(3000),true));
        var targeted=new RepositoryCatalogClient.SourceEvidence("target",1,commit,"module/Task.java",400,405,"SOURCE_LINES","task.setStatus(\"COMPLETED\");",false);
        sources.add(targeted);
        var context=new LinkedHashMap<String,Object>();context.put("contextTokenBudget",12000);
        context.put("contracts","contract ".repeat(1000));context.put("sources",sources);
        ApiTestPlanningService.fitContext(context);
        var compact=(List<RepositoryCatalogClient.SourceEvidence>)context.get("sources");
        assertTrue(compact.contains(targeted));assertTrue(compact.size()<sources.size());
        assertEquals(71,((List<?>)context.get("evidenceIndex")).size()+(int)context.get("omittedEvidenceIndexEntries"));
        assertEquals(15000,sources.getFirst().text().length());
        assertTrue(ApiTestPlanningService.estimatedTokens(canonical(context))<=12000);
    }
}
