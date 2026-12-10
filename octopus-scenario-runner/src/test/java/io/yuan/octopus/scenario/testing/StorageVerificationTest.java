package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.verification.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.StorageVerification.*;

class StorageVerificationTest {
    @Test void rejectsMistypedConnectionIdentityBeforeSavingTheInventoryAndKeepsRepairActionable() {
        var dependency=dependency("db","SQL","orders","RESPONSE",List.of("$.id"));
        var inventory=List.of(review("operation",List.of(dependency)));
        validateConnections(inventory,DatastoreDesignTest.context());
        var error=assertThrows(IllegalArgumentException.class,()->validateConnections(inventory,new DatastoreDesign.Context(Map.of(new VerificationPlan.Source("different-repo","module","sql"),"SQL"),Map.of())));
        assertTrue(FlowFailure.safeValidationReason(error).contains("重新提交存储评估"));
        var legacy=new IllegalArgumentException("必要存储缺少可用连接或执行能力：db；保留 GAP，不能跳过");
        assertTrue(FlowFailure.safeValidationReason(legacy).contains("仓库标识"));
    }
    final FullResponseCompilationTest fixture=new FullResponseCompilationTest();
    static Dependency dependency(String id,String kind,String resource,String verification,List<String> paths) {
        return new Dependency(id,kind,"REDIS".equals(kind)?"CACHE":"SOURCE_OF_TRUTH","READ",resource,new VerificationPlan.Source("repo","module",kind.toLowerCase()),paths,verification,"successful response","source-backed responsibility",List.of("S1"));
    }
    static Review review(String op,List<Dependency> deps) {return new Review(op,"COMPLETE","Read endpoint and delegated persistence/cache implementation",List.of("S1"),deps);}
    static Obligation obligation(String call,String dep,String...checks) {return new Obligation(call,dep,"VERIFY","Successful branch must match this source",List.of("S1"),List.of(checks));}
    static ApiTestPlanningService.Decision assess(Review r) {return new ApiTestPlanningService.Decision("ASSESS_STORAGE",List.of(),List.of(),"识别存储",List.of(),List.of(),null,List.of(),List.of(),List.of(),List.of(r));}
    static ApiTestPlanningService.Item withChecks(ApiTestPlanningService.Item item,List<Obligation> checks) {return new ApiTestPlanningService.Item(item.id(),item.title(),item.category(),item.preconditions(),item.steps(),item.expected(),item.evidenceIds(),item.automation(),item.missing(),new CaseDesign(item.execution().calls(),checks,null),item.gaps());}
    CaseDesign both() {
        var c=fixture.item(fixture.plan()).execution().calls().getFirst();
        var redis="""
          {"reads":[{"id":"cache","kind":"REDIS","connection":{"repositoryKey":"repo","modulePath":"module","connectionId":"redis"},"sql":null,
          "redis":{"command":"GET","keyPrefix":"orders:","key":{"source":"context","value":"id"},"field":null}}],"expected":{"$json":{"read":"cache","path":"$.value"}},"arrays":[],"times":[],"timeoutMillis":1000}
          """;
        var checks=new ArrayList<>(c.checks());checks.add(new CaseDesign.Check("cache",DatastoreChecks.RESPONSE,null,redis));
        var call=new CaseDesign.Call(c.id(),c.operationRef(),c.inputs(),c.outputs(),c.expectedStatus(),checks,c.evidenceIds());
        return new CaseDesign(List.of(call),List.of(obligation("get","db","full"),obligation("get","cache","cache")),List.of(review(c.operationRef(),List.of(
                dependency("db","SQL","orders","RESPONSE",List.of("$.id","$.status")),dependency("cache","REDIS","orders:","RESPONSE",List.of("$"))))));
    }
    @Test void oneHttpCallCanCoverBothSourcesButRedisCannotSubstituteForDatabase() {
        var p=both();validateEmbedded(p,Set.of("S1"));var report=inspect(p,DatastoreDesignTest.context());
        assertTrue(report.complete());assertEquals(2,report.entries().size());
        var missing=new CaseDesign(p.calls(),List.of(p.storageChecks().getLast()),p.storageReviews());
        assertThrows(IllegalArgumentException.class,()->inspect(missing,DatastoreDesignTest.context()));
        var fake=new CaseDesign(p.calls(),List.of(obligation("get","db","cache"),p.storageChecks().getLast()),p.storageReviews());
        assertThrows(IllegalArgumentException.class,()->inspect(fake,DatastoreDesignTest.context()));
    }
    @Test void havingTheRightTableReadIsNotEnoughIfItsFieldsComeFromLiteralsOrAnotherSource() {
        var p=both();var c=p.calls().getFirst();var checks=new ArrayList<>(c.checks());
        checks.set(0,new CaseDesign.Check("full",DatastoreChecks.RESPONSE,null,fixture.plan().replace("{\"$column\":\"status\"}","\"PAID\"")));
        var fake=new CaseDesign(List.of(new CaseDesign.Call(c.id(),c.operationRef(),c.inputs(),c.outputs(),200,checks,c.evidenceIds())),p.storageChecks(),p.storageReviews());
        assertThrows(IllegalArgumentException.class,()->inspect(fake,DatastoreDesignTest.context()));
        assertThrows(IllegalArgumentException.class,()->inspect(p,DatastoreDesign.Context.empty()));
    }
    @Test void explicitlyUnsupportedStoreStaysAGapAndCannotBeDeclaredComplete() {
        var p=both();var dep=new Dependency("graph","NEO4J","GRAPH","READ","Task",null,List.of("$.id"),"RESPONSE","normal branch","graph source",List.of("S1"));
        var gap=new CaseDesign(p.calls(),List.of(new Obligation("get","graph","GAP","Neo4j verifier unavailable",List.of("S1"),List.of())),List.of(review(p.calls().getFirst().operationRef(),List.of(dep))));
        var report=inspect(gap,DatastoreDesign.Context.empty());assertFalse(report.complete());
        assertThrows(IllegalArgumentException.class,()->requireComplete(report));
        var claimed=new CaseDesign(p.calls(),List.of(obligation("get","graph","full")),gap.storageReviews());
        assertThrows(IllegalArgumentException.class,()->inspect(claimed,DatastoreDesignTest.context()));
    }
    @Test void noStoreAndBranchExclusionsNeedEvidenceAndUnknownReferencesCannotPass() {
        var p=both();var none=new CaseDesign(p.calls(),List.of(),List.of(review(p.calls().getFirst().operationRef(),List.of())));
        validateEmbedded(none,Set.of("S1"));assertTrue(inspect(none,DatastoreDesign.Context.empty()).complete());
        assertThrows(IllegalArgumentException.class,()->validateEmbedded(none,Set.of("other")));
        var excluded=new CaseDesign(p.calls(),List.of(new Obligation("get","db","NOT_APPLICABLE","Input rejects before datastore access",List.of("S1"),List.of()),p.storageChecks().getLast()),p.storageReviews());
        validateEmbedded(excluded,Set.of("S1"));assertTrue(inspect(excluded,DatastoreDesignTest.context()).complete());
        var unknown=new CaseDesign(p.calls(),List.of(obligation("anotherCall","db","full"),p.storageChecks().getLast()),p.storageReviews());
        assertThrows(IllegalArgumentException.class,()->inspect(unknown,DatastoreDesignTest.context()));
    }
    @Test void inventoryCannotBeDerivedFromAlreadyChosenChecksOrSilentlyLoseDependenciesOnResume() {
        var p=both();var item=withChecks(fixture.item(fixture.plan()),List.of(obligation("get","db","full")));
        assertThrows(IllegalArgumentException.class,()->attach(item,List.of()));
        var reads=new ArrayList<ApiTestPlanningService.ReadEvent>();var r=p.storageReviews().getFirst();
        save(List.of(r),reads,Set.of(r.operationRef()),Set.of("S1"));
        assertEquals(List.of(r),reviews(Arrays.asList(read(canonical(reads),ApiTestPlanningService.ReadEvent[].class))));
        assertThrows(IllegalArgumentException.class,()->save(List.of(review(r.operationRef(),List.of())),reads,Set.of(r.operationRef()),Set.of("S1")));
        var partial=new Review(r.operationRef(),"PARTIAL","Delegated source not read",List.of("S1"),r.dependencies());
        assertThrows(IllegalArgumentException.class,()->attach(item,List.of(partial)));
    }
    @Test void legacyIntentHashesRemainUnchangedAndNewIntentKeepsSourceDecisions() {
        var legacy=fixture.item(fixture.plan()).execution();assertEquals(canonical(Map.of("calls",legacy.calls())),canonical(legacy));
        var restored=read(canonical(both()),CaseDesign.class);assertEquals(both(),restored);
        var item=withChecks(fixture.item(fixture.plan()),List.of(obligation("get","db","full")));
        var attached=attach(item,List.of(review(fixture.operation().ref(),List.of(dependency("db","SQL","orders","RESPONSE",List.of("$.id","$.status"))))));
        var flow=DesignedCaseCompiler.materialize(attached,Map.of(fixture.operation().ref(),fixture.operation()),"scope",DatastoreDesignTest.context());
        assertEquals(attached.execution(),flow.testPoints().getFirst().design().intent());CaseDesign.validateTrace(flow);
    }
}
