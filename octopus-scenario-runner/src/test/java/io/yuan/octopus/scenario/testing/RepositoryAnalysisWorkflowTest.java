package io.yuan.octopus.scenario.testing;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static io.yuan.octopus.scenario.testing.RepositoryAnalysisService.*;
import static io.yuan.octopus.scenario.testing.RepositoryAnalysisWorkflow.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;

class RepositoryAnalysisWorkflowTest {
    @Test void batchExceedingRemainingBudgetIsRepairedBeforeAnyRead() {
        var fixture=new JpaChainWorkspaceStoreTest();var catalog=mock(RepositoryCatalogClient.class);var llm=mock(FlowModelClient.class);
        var first=new AtomicBoolean(true);
        try(var app=fixture.open("batch_budget_"+UUID.randomUUID())) {
            var store=app.getBean(RepositoryAnalysisStore.class);store.start(request);store.claim(id(request),"owner");
            store.update(id(request),"owner",r->{r.inventory=inventory;r.plan=plan();r.tasks=new ArrayList<>();for(var task:r.plan.tasks()) {var t=new TaskRun(task);t.rounds=10;t.sources.add(new RepositoryCatalogClient.SourceEvidence(task.id(),task.id().equals("billing")?1:2,request.commitId(),task.id()+"/Source.java",1,2,"REPOSITORY_CODE","class Source {}",false));r.tasks.add(t);}});
            when(llm.repositoryStage(any(),anyMap())).thenAnswer(inv->{Map<String,Object> c=inv.getArgument(1);
                if(c.get("stage").equals("ANALYZE")) {
                    var task=(Task)c.get("task");
                    if(first.getAndSet(false)) {var options=new io.yuan.octopus.infra.common.SourceExploration.Options("identity/Source.java",null,null,null,null,null,null,null,null,1,2);var call=new io.yuan.octopus.infra.common.SourceExploration.Call("READ_FILE",options);return response(new Decision("BATCH",List.of(),null,null,null,null,null,List.of(call,call,call)));}
                    if(task.id().equals("identity"))assertTrue(c.get("toolFeedback").toString().contains("剩余读取预算"));
                    return response(new Decision("DONE",null,null,null,null,memory(task.id(),"S1")));
                }
                return response(new Synthesis(List.of("identity","billing"),new Report("all",List.of(new ModuleRole("identity","role",List.of("S1")),new ModuleRole("billing","role",List.of("S2"))),List.of(),List.of())));
            });
            new RepositoryAnalysisWorkflow(store,catalog,llm).execute(id(request),"owner");
            assertEquals("READY",store.get(id(request)).state,()->canonical(store.get(id(request)).failure));verifyNoInteractions(catalog);
        }
    }
    @Test void truncatedFileCanIncludeNavigationIndexAlongsideItsSource() {
        var source=new RepositoryCatalogClient.SourceEvidence("source",1,"a".repeat(40),"api/Large.java",1,1000,"REPOSITORY_CODE","class Large {}",true);
        var index=new RepositoryCatalogClient.SourceEvidence("index",1,"a".repeat(40),"api/Large.java",1,1000,"SOURCE_INDEX","api/Large.java#finish",false);
        assertDoesNotThrow(()->validateReadResults(List.of("api/Large.java"),List.of(source,index)));
        assertThrows(IllegalArgumentException.class,()->validateReadResults(List.of("api/Large.java"),List.of(index)));
        assertThrows(IllegalArgumentException.class,()->validateReadResults(List.of("api/Large.java"),List.of(source,source)));
        assertThrows(IllegalArgumentException.class,()->validateReadResults(List.of("api/Large.java"),List.of(source,index,index)));
        assertThrows(IllegalArgumentException.class,()->validateReadResults(List.of("api/Other.java"),List.of(source,index)));
    }
    @Test void navigationIndexCannotSupportBehaviorClaims() {
        var source=new RepositoryCatalogClient.SourceEvidence("index",2,request.commitId(),"identity/Large.java",1,1000,"SOURCE_INDEX","identity/Large.java#finish",false);
        var report=memory("identity","index");
        var packet=packet(inventory,List.of(source));
        assertThrows(ReportValidationException.class,()->validateReport(report,packet));
        assertTrue(referenceIssues(report,packet).stream().allMatch(issue->"NAVIGATION_ONLY".equals(issue.get("reason"))));
    }
    final Request request=new Request("repo:orchestration","main","a".repeat(40),"test","fixture",false,"查明跨模块签名和加密上下文");
    final RepositoryCatalogClient.Inventory inventory=new RepositoryCatalogClient.Inventory(request.repositoryKey(),"Example",request.branch(),request.commitId(),request.environment(),
        List.of(new RepositoryCatalogClient.Module(1,"billing","billing","main",List.of("main")),new RepositoryCatalogClient.Module(2,"identity","identity","main",List.of("main"))),
        List.of("README.md","billing/Billing.java","identity/Identity.java"),List.of());
    Plan plan(){return new Plan("先理解身份，再理解账单，最后汇总",List.of(new Task("identity","身份模块",List.of("identity"),"识别身份边界",List.of()),new Task("billing","账单模块",List.of("billing"),"检查如何关联身份",List.of("identity"))));}
    Report memory(String module,String id){return new Report(module+" 的职责和边界",List.of(new ModuleRole(module,"负责 "+module,List.of(id))),List.of(new Rule("业务约束","BUSINESS","保留业务约束",List.of(module),List.of(),List.of(id),List.of("部署配置未知"))),List.of("需确认部署配置"));}
    FlowModelClient.Response response(Object body){return new FlowModelClient.Response(canonical(body),"fixture");}
    @Test void evidenceFailuresRetainSafeDiagnosticsAndResumeWithoutLosingCompletedMemory() {
        var fixture=new JpaChainWorkspaceStoreTest();var catalog=mock(RepositoryCatalogClient.class);var llm=mock(FlowModelClient.class);
        var calls=new AtomicInteger();String id=id(request);
        try(var app=fixture.open("evidence_resume_"+UUID.randomUUID())) {
            var store=app.getBean(RepositoryAnalysisStore.class);store.start(request);store.claim(id,"first");
            store.update(id,"first",r->{r.inventory=inventory;r.plan=plan();r.tasks=new ArrayList<>(r.plan.tasks().stream().map(TaskRun::new).toList());
                var first=r.tasks.getFirst();first.memory=memory("identity","identity-source");first.state="COMPLETED";
                first.sources.add(new RepositoryCatalogClient.SourceEvidence("identity-source",2,request.commitId(),"identity/Identity.java",1,2,"CODE","class Identity {}",false));
                var second=r.tasks.get(1);second.sources.add(new RepositoryCatalogClient.SourceEvidence("billing-source",1,request.commitId(),"billing/Billing.java",1,2,"CODE","class Billing {}",false));
                second.sources.add(new RepositoryCatalogClient.SourceEvidence("unsupported",1,request.commitId(),"billing/build.gradle",1,1,"UNSUPPORTED","",false));});
            String taskId=store.get(id).taskId,savedMemory=canonical(store.get(id).tasks.getFirst().memory);
            when(llm.repositoryStage(any(),anyMap())).thenAnswer(inv->{Map<String,Object> c=inv.getArgument(1);
                if(c.get("stage").equals("ANALYZE")) {
                    assertEquals(List.of("S1"),c.get("allowedEvidenceIds"));
                    String upstream=canonical(c.get("upstreamMemories"));assertFalse(upstream.contains("identity-source"));assertFalse(upstream.contains("evidenceIds"));assertTrue(upstream.contains("contextOnly"));
                    int call=calls.incrementAndGet();
                    if(call>1) {
                        assertNotNull(c.get("validationCorrection"));
                        String diagnostic=canonical(c.get("validationCorrection"));
                        assertTrue(diagnostic.contains("report.rules[0].evidenceIds[1]"));assertTrue(diagnostic.contains("UNSUPPORTED_SOURCE"));
                        assertTrue(diagnostic.contains("UNKNOWN_REFERENCE"));assertFalse(diagnostic.contains("PRIVATE_VALUE"));
                        assertTrue(c.get("toolFeedback").toString().contains("记忆未保存"));
                    }
                    if(call==2 || call==3)assertNotNull(c.get("candidateToCorrect"));
                    if(call<=3)return response(new Decision("DONE",null,null,null,null,new Report("PRIVATE_VALUE",List.of(new ModuleRole("billing","role",List.of("S1"))),
                            List.of(new Rule("rule","BUSINESS","description",List.of("billing"),List.of(),Arrays.asList("S1","S2","S99","PRIVATE_VALUE",null),List.of())),List.of())));
                    assertFalse(c.containsKey("candidateToCorrect"));
                    return response(new Decision("DONE",null,null,null,null,memory("billing","S1")));
                }
                assertEquals("SYNTHESIZE",c.get("stage"));assertFalse(c.containsKey("validationCorrection"));
                return response(new Synthesis(List.of("identity","billing"),new Report("all",List.of(new ModuleRole("identity","role",List.of("S1")),new ModuleRole("billing","role",List.of("S2"))),List.of(),List.of())));
            });
            var workflow=new RepositoryAnalysisWorkflow(store,catalog,llm);workflow.execute(id,"first");
            var failed=store.get(id);assertEquals("FAILED",failed.state);assertNull(failed.tasks.get(1).memory);
            assertNotNull(failed.lastValidationDiagnostic);assertFalse(canonical(failed).contains("PRIVATE_VALUE"));
            assertEquals(3,failed.tasks.get(1).toolHistory.stream().filter(e->"VALIDATION_REPAIR".equals(e.get("action"))).count());
            assertTrue(failed.tasks.get(1).toolFeedback.contains("次数已用完"));
            store.start(request);store.claim(id,"resumed");workflow.execute(id,"resumed");
            var complete=store.get(id);assertEquals("READY",complete.state,()->canonical(complete.failure));
            assertEquals(taskId,complete.taskId);assertEquals(savedMemory,canonical(complete.tasks.getFirst().memory));
            assertEquals(4,calls.get());assertEquals(2,complete.tasks.get(1).sources.size());assertNull(complete.lastValidationDiagnostic);
            assertEquals(List.of("billing-source"),complete.tasks.get(1).memory.rules().getFirst().evidenceIds());verifyNoInteractions(catalog);
        }
    }
    @Test void memoryLengthBudgetUsesModelAliasesInsteadOfExpandedStorageReferences() {
        var fixture=new JpaChainWorkspaceStoreTest();var catalog=mock(RepositoryCatalogClient.class);var llm=mock(FlowModelClient.class);String id=id(request);
        var combined=new Plan("all",List.of(new Task("all","all",List.of("identity","billing"),"objective",List.of())));
        var aliases=java.util.stream.IntStream.rangeClosed(1,16).mapToObj(i->"S"+i).toList();
        var draft=new Report("summary".repeat(140),List.of(new ModuleRole("billing","billing",aliases),new ModuleRole("identity","identity",List.of())),
                java.util.stream.IntStream.range(0,8).mapToObj(i->new Rule("rule "+i,"BUSINESS","description",List.of("billing"),List.of(),aliases,List.of())).toList(),List.of());
        assertTrue(canonical(draft).length()<6000);
        try(var app=fixture.open("alias_length_"+UUID.randomUUID())) {
            var store=app.getBean(RepositoryAnalysisStore.class);store.start(request);store.claim(id,"worker");
            store.update(id,"worker",r->{r.inventory=inventory;r.plan=combined;r.tasks=new ArrayList<>(List.of(new TaskRun(combined.tasks().getFirst())));
                for(int i=0;i<16;i++)r.tasks.getFirst().sources.add(new RepositoryCatalogClient.SourceEvidence(UUID.randomUUID().toString(),1,request.commitId(),"billing/File"+i+".java",1,2,"CODE","class Example {}",false));});
            assertTrue(canonical(restoreReferences(draft,packet(inventory,store.get(id).tasks.getFirst().sources))).length()>6000);
            when(llm.repositoryStage(any(),anyMap())).thenAnswer(inv->{Map<String,Object> c=inv.getArgument(1);
                return c.get("stage").equals("ANALYZE")?response(new Decision("DONE",null,null,null,null,draft)):response(new Synthesis(List.of("all"),draft));});
            new RepositoryAnalysisWorkflow(store,catalog,llm).execute(id,"worker");
            assertEquals("READY",store.get(id).state,()->canonical(store.get(id).failure));assertEquals(1,store.get(id).tasks.getFirst().attempts);verifyNoInteractions(catalog);
        }
    }
    @Test void everyPlannedTaskRequiresConfigurationInvestigationWithoutEnvironmentScope() {
        var first=plan().tasks().getFirst();var missing=new Task(first.id(),first.title(),first.modulePaths(),first.objective(),first.dependsOn(),null);
        assertThrows(ReportValidationException.class,()->validatePlan(new Plan("missing configuration scope",List.of(missing,plan().tasks().get(1))),inventory));
        assertDoesNotThrow(()->validatePlan(plan(),inventory));
        var overview=overview(inventory);assertFalse(overview.containsKey("environment"));assertNotNull(overview.get("requiredTopics"));assertNotNull(overview.get("configurationFiles"));
    }
    private FlowModelClient.Response unknownStage(Map<String,Object> context) {
        if(context.get("stage").equals("ANALYZE")) {
            var task=(Task)context.get("task");
            return response(new Decision("DONE",null,null,null,null,new Report("缺少直接证据",task.modulePaths().stream().map(m->new ModuleRole(m,"职责未知",List.<String>of())).toList(),List.of(),List.of("需继续取证"))));
        }
        assertEquals("SYNTHESIZE",context.get("stage"));assertEquals("",context.get("previousFailure"));
        return response(new Synthesis(List.of("identity","billing"),new Report("缺少直接证据",inventory.modules().stream().map(m->new ModuleRole(m.modulePath(),"职责未知",List.<String>of())).toList(),List.of(),List.of("需继续取证"))));
    }
    @Test void planningCorrectsUnknownAndMissingModulesBeforeAnyTaskIsSaved() {
        var fixture=new JpaChainWorkspaceStoreTest();var catalog=mock(RepositoryCatalogClient.class);var llm=mock(FlowModelClient.class);var calls=new AtomicInteger();String id=id(request);
        try(var app=fixture.open("plan_module_repairs_"+UUID.randomUUID())) {
            var store=app.getBean(RepositoryAnalysisStore.class);store.start(request);store.claim(id,"worker");store.update(id,"worker",r->r.inventory=inventory);
            when(llm.repositoryStage(any(),anyMap())).thenAnswer(inv->{Map<String,Object> c=inv.getArgument(1);
                if(!c.get("stage").equals("PLAN"))return unknownStage(c);
                assertNull(store.get(id).plan);assertTrue(store.get(id).tasks==null || store.get(id).tasks.isEmpty());
                assertEquals(List.of("billing","identity"),c.get("allowedModulePaths"));assertNotNull(c.get("planConstraints"));
                int n=calls.incrementAndGet();
                if(n==1)return response(new Plan("invalid",List.of(new Task("first","title",List.of("not-a-module/private-value"),"objective",List.of()))));
                if(n==2){assertTrue(c.get("previousFailure").toString().contains("tasks[0].modulePaths[0]"));assertFalse(canonical(c).contains("private-value"));return response(new Plan("missing",List.of(plan().tasks().getFirst())));}
                assertTrue(c.get("previousFailure").toString().contains("遗漏 1 个模块"));return response(plan());
            });
            new RepositoryAnalysisWorkflow(store,catalog,llm).execute(id,"worker");
            assertEquals("READY",store.get(id).state,()->canonical(store.get(id).failure));assertEquals(3,calls.get());verifyNoInteractions(catalog);
        }
    }
    @Test void persistentPlanningFailureIsBoundedAndResumesTheSameTaskWithoutInvalidPlan() {
        var fixture=new JpaChainWorkspaceStoreTest();var catalog=mock(RepositoryCatalogClient.class);var llm=mock(FlowModelClient.class);var calls=new AtomicInteger();String id=id(request);
        try(var app=fixture.open("plan_module_retry_"+UUID.randomUUID())) {
            var store=app.getBean(RepositoryAnalysisStore.class);store.start(request);store.claim(id,"first");store.update(id,"first",r->r.inventory=inventory);
            String taskId=store.get(id).taskId;
            when(llm.repositoryStage(any(),anyMap())).thenAnswer(inv->{Map<String,Object> c=inv.getArgument(1);
                if(!c.get("stage").equals("PLAN"))return unknownStage(c);
                if(calls.incrementAndGet()<=3)return response(new Plan("invalid",List.of(new Task("first","title",List.of("private-value"),"objective",List.of()))));
                return response(plan());
            });
            new RepositoryAnalysisWorkflow(store,catalog,llm).execute(id,"first");
            var failed=store.get(id);assertEquals("FAILED",failed.state);assertNull(failed.plan);assertTrue(failed.tasks==null || failed.tasks.isEmpty());assertEquals(3,calls.get());
            assertTrue(failed.failure.message().contains("tasks[0].modulePaths[0]"));assertFalse(canonical(failed).contains("private-value"));assertNotNull(failed.previousFailure);
            store.start(request);store.claim(id,"resume");new RepositoryAnalysisWorkflow(store,catalog,llm).execute(id,"resume");
            assertEquals("READY",store.get(id).state,()->canonical(store.get(id).failure));assertEquals(taskId,store.get(id).taskId);assertEquals(4,calls.get());verifyNoInteractions(catalog);
        }
    }
    @Test void rootModuleIdentityMustBeCopiedExactlyAndNestedDirectoriesAreNotModules() {
        var root=new RepositoryCatalogClient.Inventory(request.repositoryKey(),"root",request.branch(),request.commitId(),null,List.of(new RepositoryCatalogClient.Module(1,"root","",request.branch(),List.of(request.branch()))),List.of("src/Main.java"),List.of());
        assertDoesNotThrow(()->validatePlan(new Plan("root",List.of(new Task("root","title",List.of(""),"objective",List.of()))),root));
        for(String invalid:List.of(".","src","root"))assertThrows(ReportValidationException.class,()->validatePlan(new Plan("bad",List.of(new Task("root","title",List.of(invalid),"objective",List.of()))),root));
    }

    @Test void truncatedSynthesisCompactsAndPersistsRecoveryWithoutRepeatingCompletedTasks() {
        var fixture=new JpaChainWorkspaceStoreTest();var catalog=mock(RepositoryCatalogClient.class);var llm=mock(FlowModelClient.class);var calls=new AtomicInteger();
        String id=id(request),db="truncated_summary_"+UUID.randomUUID();String memories,taskId;var budgets=new ArrayList<Integer>();
        when(llm.repositoryStage(any(),anyMap())).thenAnswer(inv->{Map<String,Object> c=inv.getArgument(1);
            assertEquals("SYNTHESIZE",c.get("stage"));assertEquals(2,((List<?>)c.get("memories")).size());assertEquals(List.of("identity","billing"),c.get("expectedTaskIds"));
            int budget=((Number)c.get("outputCharacterBudget")).intValue();budgets.add(budget);
            assertTrue(budget<10000);assertNotNull(c.get("compactOutputInstructions"));
            if(calls.incrementAndGet()<=2)return new FlowModelClient.Response("{\"report\":\"PRIVATE_PARTIAL","fixture","length",16000,16000);
            assertTrue(c.get("previousFailure").toString().contains("OUTPUT_TRUNCATED"));assertNotNull(c.get("formatCorrection"));
            assertFalse(canonical(c).contains("PRIVATE_PARTIAL"));
            var report=new Report("全部模块",List.of(new ModuleRole("identity","职责未知",List.of()),new ModuleRole("billing","职责未知",List.of())),List.of(),List.of("仍需运行时证据"));
            return new FlowModelClient.Response(canonical(new Synthesis(List.of("identity","billing"),report)),"fixture","stop",1000,32000);
        });
        try(var app=fixture.open(db)) {
            var store=app.getBean(RepositoryAnalysisStore.class);store.start(request);store.claim(id,"first");
            store.update(id,"first",r->{r.inventory=inventory;r.plan=plan();r.tasks=new ArrayList<>(plan().tasks().stream().map(TaskRun::new).toList());
                r.tasks.forEach(t->{t.memory=new Report("unknown",t.task.modulePaths().stream().map(m->new ModuleRole(m,"未知",List.<String>of())).toList(),List.of(),List.of("仍需运行时证据"));t.state="COMPLETED";});
                // Existing checkpoints have no stop reason but do record a long, incomplete response.
                r.lastFormatDiagnostic=Map.of("stage","SYNTHESIZE","taskId","","issue","JSON_SYNTAX：返回可能未完整输出","responseCharacters",16451);});
            memories=canonical(store.get(id).tasks);taskId=store.get(id).taskId;
            new RepositoryAnalysisWorkflow(store,catalog,llm).execute(id,"first");
            var failed=store.get(id);assertEquals("FAILED",failed.state);assertNull(failed.report);assertEquals(memories,canonical(failed.tasks));
            assertEquals(2,failed.synthesisAttempts);assertEquals(2,failed.synthesisHistory.size());assertTrue(failed.failure.message().contains("OUTPUT_TRUNCATED"));
            assertTrue(failed.synthesisCharacterBudget<budgets.getLast());assertFalse(canonical(failed).contains("PRIVATE_PARTIAL"));
            assertEquals("length",failed.synthesisHistory.getLast().get("finishReason"));
        }
        try(var app=fixture.open(db)) {
            var store=app.getBean(RepositoryAnalysisStore.class);int budget=store.get(id).synthesisCharacterBudget;
            store.start(request);store.claim(id,"resume");new RepositoryAnalysisWorkflow(store,catalog,llm).execute(id,"resume");
            var complete=store.get(id);assertEquals("READY",complete.state,()->canonical(complete.failure));
            assertEquals(taskId,complete.taskId);assertEquals(memories,canonical(complete.tasks));assertEquals(budget,budgets.getLast());
            assertEquals(3,complete.synthesisHistory.size());assertEquals("COMPLETED",complete.synthesisHistory.getLast().get("action"));assertEquals("stop",complete.synthesisHistory.getLast().get("finishReason"));
            assertEquals(2,complete.report.modules().size());assertNull(complete.lastFormatDiagnostic);
        }
        verifyNoInteractions(catalog);assertEquals(3,calls.get());
    }
    @Test void synthesisFormatRepairDoesNotConsumeContractRepairAndAliasesRestoreEvidence() {
        var fixture=new JpaChainWorkspaceStoreTest();var catalog=mock(RepositoryCatalogClient.class);var llm=mock(FlowModelClient.class);var calls=new AtomicInteger();String id=id(request);
        try(var app=fixture.open("synthesis_separate_repairs_"+UUID.randomUUID())) {
            var store=app.getBean(RepositoryAnalysisStore.class);store.start(request);store.claim(id,"worker");
            store.update(id,"worker",r->{r.inventory=inventory;r.plan=plan();r.tasks=new ArrayList<>(plan().tasks().stream().map(TaskRun::new).toList());r.tasks.forEach(t->{String ref=t.task.id()+"-long-source-id";t.memory=memory(t.task.id(),ref);t.state="COMPLETED";t.sources.add(new RepositoryCatalogClient.SourceEvidence(ref,t.task.id().equals("identity")?2:1,request.commitId(),t.task.id()+"/Example.java",1,2,"CODE","class Example {}",false));});});
            String before=canonical(store.get(id).tasks);
            when(llm.repositoryStage(any(),anyMap())).thenAnswer(inv->{Map<String,Object> c=inv.getArgument(1);
                assertEquals("SYNTHESIZE",c.get("stage"));assertEquals(List.of("S1","S2"),c.get("allowedEvidenceIds"));assertFalse(canonical(c.get("memories")).contains("long-source-id"));assertNotNull(c.get("requiredFields"));
                int n=calls.incrementAndGet();if(n==1)return new FlowModelClient.Response("{\"report\":","fixture");
                if(n==2){assertTrue(c.get("previousFailure").toString().contains("JSON_SYNTAX"));return response(new Synthesis(List.of("identity","billing"),new Report("完整报告",List.of(new ModuleRole("identity","身份",null)),List.of(),List.of())));}
                assertTrue(c.get("previousFailure").toString().contains("report.modules[0].evidenceIds"));
                return response(new Synthesis(List.of("identity","billing"),new Report("全部模块",List.of(new ModuleRole("identity","身份",List.of("S1")),new ModuleRole("billing","账单",List.of("S2"))),List.of(),List.of())));
            });
            new RepositoryAnalysisWorkflow(store,catalog,llm).execute(id,"worker");var run=store.get(id);
            assertEquals("READY",run.state,()->canonical(run.failure));assertEquals(3,calls.get());assertEquals(before,canonical(run.tasks));
            assertEquals(List.of("identity-long-source-id"),run.report.modules().getFirst().evidenceIds());assertEquals(List.of("billing-long-source-id"),run.report.modules().get(1).evidenceIds());verifyNoInteractions(catalog);
        }
    }

    @Test void synthesisRetainsExactLastLimitFailureAndRetriesOnlyAllMemories() {
        var fixture=new JpaChainWorkspaceStoreTest();var catalog=mock(RepositoryCatalogClient.class);var llm=mock(FlowModelClient.class);var calls=new AtomicInteger();
        String id=id(request),db="synthesis_limits_"+UUID.randomUUID();String memories;
        when(llm.repositoryStage(any(),anyMap())).thenAnswer(inv->{Map<String,Object> c=inv.getArgument(1);
            assertEquals("SYNTHESIZE",c.get("stage"));assertEquals(2,((List<?>)c.get("memories")).size());assertFalse(c.containsKey("sources"));
            assertEquals(30,((Map<?,?>)c.get("reportLimits")).get("questions"));assertTrue(c.get("consolidationInstructions").toString().contains("保留所有未解决事项"));
            int n=calls.incrementAndGet();if(n==2){assertTrue(c.get("previousFailure").toString().contains("report.questions 共 34 项"));assertNotNull(c.get("candidateToCorrect"));}
            if(n==3)assertTrue(c.get("previousFailure").toString().contains("report.questions 共 31 项"));
            return response(new Synthesis(List.of("identity","billing"),new Report("全部模块",List.of(new ModuleRole("identity","身份职责未知",List.of()),new ModuleRole("billing","账单职责未知",List.of())),List.of(),Collections.nCopies(n==1?34:n==2?31:2,"需要确认部署约束"))));
        });
        try(var app=fixture.open(db)) {
            var store=app.getBean(RepositoryAnalysisStore.class);store.start(request);store.claim(id,"first");
            store.update(id,"first",r->{r.inventory=inventory;r.plan=plan();r.tasks=new ArrayList<>(plan().tasks().stream().map(TaskRun::new).toList());r.tasks.forEach(t->{t.memory=new Report("未确认的职责",t.task.modulePaths().stream().map(m->new ModuleRole(m,"未知",List.<String>of())).toList(),List.of(),List.of("待查证"));t.state="COMPLETED";});});
            memories=canonical(store.get(id).tasks);
            new RepositoryAnalysisWorkflow(store,catalog,llm).execute(id,"first");
            var run=store.get(id);assertEquals("FAILED",run.state);assertNull(run.report);assertEquals(2,run.synthesisAttempts);
            assertTrue(run.failure.message().contains("report.questions 共 31 项，最多允许 30 项"));assertEquals(run.failure.message(),run.previousFailure);assertEquals(memories,canonical(run.tasks));
        }
        try(var app=fixture.open(db)) {
            var store=app.getBean(RepositoryAnalysisStore.class);store.start(request);store.claim(id,"resume");
            new RepositoryAnalysisWorkflow(store,catalog,llm).execute(id,"resume");
            var run=store.get(id);assertEquals("READY",run.state);assertEquals(3,run.synthesisAttempts);assertEquals(memories,canonical(run.tasks));assertEquals(List.of("identity","billing"),run.summarizedTaskIds);
        }
        verifyNoInteractions(catalog);verify(llm,times(3)).repositoryStage(any(),anyMap());
    }

    @Test void reportDiagnosticsExposeSchemaIndicesButNeverRejectedModelTitles() {
        var packet=packet(inventory,List.of());
        var invalid=new Report("summary",List.of(new ModuleRole("billing","role",List.of())),List.of(new Rule("secret-title-do-not-return","BUSINESS","description",List.of("billing"),Collections.nCopies(13,"value"),List.of(),List.of())),List.of());
        var error=assertThrows(ReportValidationException.class,()->validateReport(invalid,packet));
        var failure=FlowFailure.validation(error);
        assertTrue(failure.getMessage().contains("report.rules[0].clientPreparation 共 13 项，最多允许 12 项"));assertFalse(failure.getMessage().contains("secret-title"));
        assertNull(FlowFailure.safeValidationReason(new IllegalArgumentException("report.questions injected-secret")));
    }

    @Test void fileSelectionDiagnosticsSeparateCountDuplicateMissingAndVersionErrors() {
        var issues=toolIssues(new Decision("READ",Arrays.asList("identity/Identity.java","identity/Identity.java",null,"../private/secret","README.md","README.md","README.md"),null,null,null,null),inventory);
        assertTrue(issues.stream().anyMatch(s->s.contains("实际为 7 个")));
        assertTrue(issues.stream().anyMatch(s->s.contains("files[1]") && s.contains("重复")));
        assertTrue(issues.stream().anyMatch(s->s.contains("files[2]") && s.contains("不能为空")));
        assertTrue(issues.stream().anyMatch(s->s.contains("files[3]") && s.contains("当前仓库提交")));
        assertFalse(canonical(issues).contains("private/secret"));
        assertFalse(toolIssues(new Decision("READ",null,null,null,null,null),inventory).isEmpty());
        assertFalse(toolIssues(new Decision("READ",List.of(),null,null,null,null),inventory).isEmpty());
        assertFalse(toolIssues(new Decision("OTHER",null,null,null,null,null),inventory).isEmpty());
        assertEquals(3,toolIssues(new Decision("LIST",null,"../private","x".repeat(201),-1,null),inventory).size());
        // Cross-module evidence is allowed, but only at the exact pinned repository revision.
        assertTrue(toolIssues(new Decision("READ",List.of("billing/Billing.java","identity/Identity.java"),null,null,null,null),inventory).isEmpty());
    }

    @Test void rejectedReadAndListAreCorrectedBeforeAnyFileAccess() { exerciseToolRecovery(false); }
    @Test void repeatedInvalidReadStopsAfterTwoCorrectionsAndResumesWithoutLosingMemory() { exerciseToolRecovery(true); }
    @SuppressWarnings("unchecked") private void exerciseToolRecovery(boolean exhaust) {
        var fixture=new JpaChainWorkspaceStoreTest();var catalog=mock(RepositoryCatalogClient.class);var llm=mock(FlowModelClient.class);
        var calls=new AtomicInteger();String id=id(request),db="tool_repair_"+UUID.randomUUID();
        when(catalog.readFiles(eq(request),eq(List.of("billing/Billing.java")))).thenReturn(List.of(new RepositoryCatalogClient.SourceEvidence("billing-ref",1,request.commitId(),"billing/Billing.java",1,2,"CODE","class Billing {}",false)));
        when(llm.repositoryStage(any(),anyMap())).thenAnswer(inv->{Map<String,Object> c=inv.getArgument(1);
            if(c.get("stage").equals("ANALYZE")) {
                assertEquals("billing",((Task)c.get("task")).id());assertEquals(1,((List<?>)c.get("upstreamMemories")).size());
                assertEquals(6,((Map<?,?>)c.get("toolConstraints")).get("maxFilesPerRead"));
                int n=calls.incrementAndGet();
                if(n>1 && n<=3){assertTrue(c.get("toolFeedback").toString().contains("工具请求未执行"));assertTrue(((List<Map<String,Object>>)c.get("toolHistory")).stream().allMatch(h->Boolean.TRUE.equals(h.get("rejected"))));}
                if(n==1 || (exhaust && n<=3))return response(new Decision("READ",List.of("billing/Guessed.java"),null,null,null,null));
                if(!exhaust && n==2)return response(new Decision("LIST",null,"../outside","",-1,null));
                var sources=(List<RepositoryCatalogClient.SourceEvidence>)c.get("sources");
                if(sources.isEmpty())return response(new Decision("READ",List.of("billing/Billing.java"),null,null,null,null));
                return response(new Decision("DONE",null,null,null,null,memory("billing",sources.getFirst().id())));
            }
            assertEquals("SYNTHESIZE",c.get("stage"));var memories=(List<Map<String,Object>>)c.get("memories");assertEquals(2,memories.size());
            return response(new Synthesis(List.of("identity","billing"),new Report("全部模块",memories.stream().flatMap(m->((Report)m.get("memory")).modules().stream()).toList(),List.of(),List.of())));
        });
        String upstream;
        try(var app=fixture.open(db)) {
            var store=app.getBean(RepositoryAnalysisStore.class);store.start(request);store.claim(id,"worker");
            store.update(id,"worker",r->{r.inventory=inventory;r.plan=plan();r.tasks=new ArrayList<>(plan().tasks().stream().map(TaskRun::new).toList());var t=r.tasks.getFirst();t.state="COMPLETED";t.memory=memory("identity","identity-ref");t.attempts=2;t.sources.add(new RepositoryCatalogClient.SourceEvidence("identity-ref",2,request.commitId(),"identity/Identity.java",1,2,"CODE","class Identity {}",false));});
            upstream=canonical(store.get(id).tasks.getFirst());
            new RepositoryAnalysisWorkflow(store,catalog,llm).execute(id,"worker");
            var run=store.get(id);assertEquals(upstream,canonical(run.tasks.getFirst()));
            assertEquals(exhaust?"FAILED":"READY",run.state,()->canonical(run.failure));
            assertFalse(canonical(run).contains("Guessed.java"));
            if(exhaust) {
                assertEquals(3,calls.get());assertEquals(3,run.tasks.get(1).toolHistory.size());verifyNoInteractions(catalog);
                assertTrue(run.failure.message().contains("READ.files[0]"));assertTrue(run.tasks.get(1).toolFeedback.contains("次数已用完"));
            } else {assertEquals(2,run.tasks.get(1).toolHistory.stream().filter(h->Boolean.TRUE.equals(h.get("rejected"))).count());assertNull(run.tasks.get(1).error);}
        }
        if(exhaust)try(var app=fixture.open(db)) {
            var store=app.getBean(RepositoryAnalysisStore.class);store.start(request);store.claim(id,"resumed");
            new RepositoryAnalysisWorkflow(store,catalog,llm).execute(id,"resumed");
            assertEquals("READY",store.get(id).state,()->canonical(store.get(id).failure));assertEquals(upstream,canonical(store.get(id).tasks.getFirst()));
        }
        verify(catalog,times(1)).readFiles(eq(request),eq(List.of("billing/Billing.java")));verifyNoMoreInteractions(catalog);
    }

    @Test void planMustCoverEveryModuleAndDependenciesCannotPointForward() {
        assertDoesNotThrow(()->validatePlan(plan(),inventory));
        assertThrows(IllegalArgumentException.class,()->validatePlan(new Plan("遗漏",List.of(plan().tasks().getFirst())),inventory));
        assertThrows(IllegalArgumentException.class,()->validatePlan(new Plan("逆序",List.of(plan().tasks().get(1),plan().tasks().getFirst())),inventory));
        assertThrows(IllegalArgumentException.class,()->validatePlan(new Plan("重复",List.of(plan().tasks().getFirst(),plan().tasks().getFirst())),inventory));
        var overview=overview(inventory);assertFalse(overview.containsKey("sources"));assertFalse(overview.containsKey("files"));assertEquals(2,((List<?>)overview.get("modules")).size());
    }

    @Test void failedMiddleTaskResumesAtCheckpointAndFinalSynthesisReceivesEveryMemory() {
        exercise(true,false,false);
    }
    @Test void failedSynthesisRetriesOnlySynthesisAndCannotClaimLastModuleIsWholeRepository() {
        exercise(false,true,false);
    }
    @Test void cachedReadsAndOversizedMemoryAreCorrectedWithoutRereadingSources() {
        exercise(false,true,true);
    }
    @SuppressWarnings("unchecked") private void exercise(boolean failModule,boolean failSynthesis,boolean repairMemory) {
        var fixture=new JpaChainWorkspaceStoreTest();var catalog=mock(RepositoryCatalogClient.class);var llm=mock(FlowModelClient.class);
        when(catalog.inventory(anyString(),anyString(),anyString(),anyString())).thenReturn(inventory);
        when(catalog.readFiles(any(),anyList())).thenAnswer(inv->{List<String> files=inv.getArgument(1);return files.stream().map(file->new RepositoryCatalogClient.SourceEvidence("ref-"+file.split("/")[0],file.startsWith("billing")?1:2,request.commitId(),file,1,4,"REPOSITORY_CODE","class Example {}",false)).toList();});
        var repeatRead=new AtomicBoolean(repairMemory);var oversized=new AtomicBoolean(repairMemory);
        var moduleFailure=new AtomicBoolean(failModule);var synthesisFailure=new AtomicInteger(failSynthesis?2:0);var calls=new ArrayList<String>();
        when(llm.repositoryStage(any(),anyMap())).thenAnswer(inv->{
            Map<String,Object> c=inv.getArgument(1);assertEquals(request.goal(),c.get("goal"));String stage=(String)c.get("stage");calls.add(stage);
            if(stage.equals("PLAN"))return response(plan());
            if(stage.equals("ANALYZE")) {
                var task=(Task)c.get("task");
                if("COMPACT".equals(c.get("mode"))) {
                    assertFalse(c.containsKey("sources"));assertFalse(c.containsKey("toolHistory"));
                    var rejected=(Decision)c.get("candidateToCorrect");assertNotNull(rejected.memory());
                    var base=rejected.memory();
                    return response(new Decision("DONE",null,null,null,null,new Report(base.summary(),base.modules(),base.rules(),base.questions().stream().distinct().toList())));
                }
                if(task.id().equals("billing") && moduleFailure.getAndSet(false))throw new FlowFailure(FlowFailure.Code.MODEL_TIMEOUT);
                var sources=(List<RepositoryCatalogClient.SourceEvidence>)c.get("sources");
                if(sources.isEmpty())return response(new Decision("READ",List.of(task.id()+"/"+(task.id().equals("billing")?"Billing":"Identity")+".java"),null,null,null,null));
                if(task.id().equals("identity") && repeatRead.getAndSet(false))return response(new Decision("READ",List.of("identity/Identity.java"),null,null,null,null));
                if(task.id().equals("identity") && oversized.getAndSet(false)) {
                    assertTrue(c.get("toolFeedback").toString().contains("已经读取"));
                    var base=memory(task.id(),sources.getFirst().id());
                    return response(new Decision("DONE",null,null,null,null,new Report(base.summary(),base.modules(),base.rules(),Collections.nCopies(20,"需要确认部署背景。".repeat(50)))));
                }
                if(task.id().equals("identity") && repairMemory)assertTrue(c.get("toolFeedback").toString().contains("压缩"));
                if(task.id().equals("billing"))assertEquals(1,((List<?>)c.get("upstreamMemories")).size());
                return response(new Decision("DONE",null,null,null,null,memory(task.id(),sources.getFirst().id())));
            }
            var memories=(List<Map<String,Object>>)c.get("memories");assertEquals(2,memories.size());assertFalse(c.containsKey("sources"));
            assertEquals(Set.of("identity","billing"),new HashSet<>((List<String>)c.get("expectedTaskIds")));
            var roles=memories.stream().flatMap(m->((Report)m.get("memory")).modules().stream()).toList();
            var rules=memories.stream().flatMap(m->((Report)m.get("memory")).rules().stream()).toList();
            return response(new Synthesis(synthesisFailure.getAndDecrement()>0?List.of("billing"):List.of("identity","billing"),new Report("完整仓库：身份和账单共同构成业务",roles,rules,List.of("部署配置仍待确认"))));
        });
        String db="orchestration_"+UUID.randomUUID();String id=id(request);String firstMemory;
        try(var app=fixture.open(db)) {
            var store=app.getBean(RepositoryAnalysisStore.class);store.start(request);store.claim(id,"one");
            new RepositoryAnalysisWorkflow(store,catalog,llm).execute(id,"one");
            var failed=store.get(id);assertEquals("FAILED",failed.state);assertNull(failed.report);
            firstMemory=canonical(failed.tasks.getFirst().memory);assertNotEquals("null",firstMemory);
            assertEquals(failModule?"REPOSITORY_MODULE":"REPOSITORY_SYNTHESIS",failed.failure.stage());
            assertFalse(store.update(id,"one",r->r.state="READY"));
        }
        try(var app=fixture.open(db)) {
            var store=app.getBean(RepositoryAnalysisStore.class);
            assertThrows(IllegalArgumentException.class,()->store.start(new Request(request.repositoryKey(),request.branch(),request.commitId(),request.environment(),request.model(),false,"different goal")));
            store.start(new Request(request.repositoryKey(),request.branch(),request.commitId(),request.environment(),request.model()));store.claim(id,"two");
            assertEquals(request.goal(),store.get(id).request.goal());
            assertEquals(firstMemory,canonical(store.get(id).tasks.getFirst().memory));
            new RepositoryAnalysisWorkflow(store,catalog,llm).execute(id,"two");
            var complete=store.get(id);assertEquals("READY",complete.state,()->canonical(complete.failure));
            assertEquals(firstMemory,canonical(complete.tasks.getFirst().memory));assertEquals(repairMemory?4:2,complete.tasks.getFirst().attempts);
            var projection=progress(complete);assertEquals("COMPLETED",projection.tasks().getFirst().activity());
            assertEquals(List.of("identity/Identity.java"),projection.tasks().getFirst().sourceFiles());
            assertEquals("READ",projection.tasks().getFirst().toolHistory().getFirst().get("action"));assertNotNull(projection.tasks().getFirst().toolHistory().getFirst().get("at"));
            assertEquals(failSynthesis?3:1,projection.synthesisAttempts());
            assertEquals(List.of("identity","billing"),complete.summarizedTaskIds);assertEquals(2,complete.report.modules().size());
            assertEquals(1,Collections.frequency(calls,"PLAN"));assertEquals(failSynthesis?3:1,Collections.frequency(calls,"SYNTHESIZE"));
            verify(catalog,times(1)).inventory(anyString(),anyString(),anyString(),anyString());verify(catalog,times(2)).readFiles(any(),anyList());
            store.start(new Request(request.repositoryKey(),request.branch(),request.commitId(),request.environment(),request.model(),true));assertNull(store.get(id).plan);
        }
    }

    @Test void exhaustedCheckpointFinishesWithExplicitUnknownsWithoutRestartingPlanOrTools() {
        var fixture=new JpaChainWorkspaceStoreTest();var catalog=mock(RepositoryCatalogClient.class);var llm=mock(FlowModelClient.class);
        var summaryAttempts=new AtomicInteger();
        when(llm.repositoryStage(any(),anyMap())).thenAnswer(inv->{
            Map<String,Object> c=inv.getArgument(1);
            if(c.get("stage").equals("ANALYZE")) {
                if(((Number)c.get("remainingRounds")).intValue()>0)return response(new Decision("LIST",null,"","",0,null));
                assertEquals(List.of("DONE"),c.get("allowedActions"));assertEquals(0,c.get("remainingRounds"));assertNotNull(c.get("toolHistory"));
                assertTrue(c.get("toolFeedback").toString().contains("本次查询与上次相同"));
                var task=(Task)c.get("task");
                return response(new Decision("DONE",null,null,null,null,new Report("取证预算耗尽，职责未确认",task.modulePaths().stream().map(p->new ModuleRole(p,"未知：缺少可用源码证据",List.<String>of())).toList(),List.of(),List.of("需补充模块源码分析"))));
            }
            boolean first=summaryAttempts.getAndIncrement()==0;
            if(!first){assertTrue(c.get("previousFailure").toString().contains("report.questions 共 31 项"));assertNotNull(c.get("candidateToCorrect"));assertEquals(2,((List<?>)c.get("memories")).size());}
            return response(new Synthesis(List.of("identity","billing"),new Report("模块尚无源码证据，不能推断运行约束",inventory.modules().stream().map(m->new ModuleRole(m.modulePath(),"未知：取证预算耗尽",List.<String>of())).toList(),List.of(),first?Collections.nCopies(31,"需进一步分析"):List.of("需进一步分析"))));
        });
        try(var app=fixture.open("budget_"+UUID.randomUUID())) {
            var store=app.getBean(RepositoryAnalysisStore.class);store.start(request);store.claim(id(request),"worker");
            store.update(id(request),"worker",r->{r.inventory=inventory;r.plan=plan();r.tasks=new ArrayList<>(plan().tasks().stream().map(TaskRun::new).toList());r.tasks.forEach(t->{t.rounds=10;t.toolHistory=null;});});
            new RepositoryAnalysisWorkflow(store,catalog,llm).execute(id(request),"worker");
            var result=store.get(id(request));assertEquals("READY",result.state,()->canonical(result.failure));assertEquals(2,result.summarizedTaskIds.size());
            assertTrue(result.packet.warnings().stream().anyMatch(w->w.contains("尚无本模块可用文件证据")));verifyNoInteractions(catalog);verify(llm,times(8)).repositoryStage(any(),anyMap());
        }
    }

    @Test void progressShowsActionsWithoutSourceBodiesAndHandlesOldInterruptedSnapshots() {
        var run=new Run(request);run.plan=plan();run.state="FAILED";run.synthesisAttempts=3;
        var task=new TaskRun(plan().tasks().getFirst());task.state="ANALYZING";task.activity="READING";task.pendingFiles=List.of("identity/Identity.java");
        task.sources.add(new RepositoryCatalogClient.SourceEvidence("ref",2,request.commitId(),"identity/Identity.java",1,4,"REPOSITORY_CODE","source body must not be copied into progress",false));
        task.toolHistory=null;run.tasks=List.of(task);run.currentTaskId=task.task.id();
        var view=progress(run);assertEquals(3,view.synthesisAttempts());assertEquals("FAILED",view.tasks().getFirst().state());
        assertEquals(List.of("identity/Identity.java"),view.tasks().getFirst().sourceFiles());assertTrue(view.tasks().getFirst().toolHistory().isEmpty());
        assertFalse(canonical(view).contains("source body must not be copied"));
        run.state="CANCELLED";assertEquals("CANCELLED",progress(run).tasks().getFirst().state());
    }

    @Test void repositoryFileSearchCannotEscapeAndReturnsExplicitPagination() {
        var files=new ArrayList<String>();for(int i=0;i<151;i++)files.add("billing/F"+i+".java");
        var index=new RepositoryCatalogClient.Inventory(inventory.repositoryKey(),inventory.name(),inventory.branch(),inventory.commitId(),inventory.environment(),inventory.modules(),files,List.of());
        var page=filePage(index,plan().tasks().get(1),"billing/","",0,false);assertEquals(true,page.get("hasMore"));assertEquals(150,((List<?>)page.get("files")).size());
        assertThrows(IllegalArgumentException.class,()->filePage(index,plan().tasks().getFirst(),"../other","",0,false));
    }
    @Test void malformedJsonIsRepairedWithoutRereadingAndSynthesisReusesAllMemories() {
        var catalog=mock(RepositoryCatalogClient.class);var llm=mock(FlowModelClient.class);
        var calls=new AtomicInteger();var summaries=new AtomicInteger();
        var plan=new Plan("归纳全部模块",List.of(new Task("all","基础组件",List.of("billing","identity"),"分析交互",List.of())));
        var fixture=new JpaChainWorkspaceStoreTest();String id=id(request);
        try(var app=fixture.open("format_recovery_"+UUID.randomUUID())) {
            var store=app.getBean(RepositoryAnalysisStore.class);store.start(request);store.claim(id,"worker");
            store.update(id,"worker",r->{r.inventory=inventory;r.plan=plan;r.tasks=new ArrayList<>(List.of(new TaskRun(plan.tasks().getFirst())));var task=r.tasks.getFirst();task.rounds=12;
                task.sources.add(new RepositoryCatalogClient.SourceEvidence("billing-source",1,request.commitId(),"billing/Billing.java",1,2,"CODE","class Billing {}",false));
                task.sources.add(new RepositoryCatalogClient.SourceEvidence("identity-source",2,request.commitId(),"identity/Identity.java",1,2,"CODE","class Identity {}",false));
                task.sources.add(new RepositoryCatalogClient.SourceEvidence("unsupported",2,request.commitId(),"README.md",1,2,"UNSUPPORTED","",false));});
            when(llm.repositoryStage(any(),anyMap())).thenAnswer(inv->{Map<String,Object> c=inv.getArgument(1);
                if(c.get("stage").equals("ANALYZE")) {
                    assertEquals(List.of("DONE"),c.get("allowedActions"));assertEquals(List.of("S1","S2"),c.get("allowedEvidenceIds"));
                    int n=calls.incrementAndGet();
                    if(n==1)return new FlowModelClient.Response("{\"action\":","fixture");
                    assertTrue(c.get("toolFeedback").toString().contains(n==2?"JSON_SYNTAX":"Decision.memory.modules"));
                    if(n==2)return new FlowModelClient.Response("{\"action\":\"DONE\",\"memory\":{\"modules\":\"bad-shape\"}}","fixture");
                    return response(new Decision("DONE",null,null,null,null,new Report("全部模块",List.of(new ModuleRole("billing","账单",List.of("S1")),new ModuleRole("identity","身份",List.of("S2"))),List.of(),List.of())));
                }
                assertEquals(1,((List<?>)c.get("memories")).size());assertFalse(c.containsKey("sources"));
                if(summaries.incrementAndGet()==1)return new FlowModelClient.Response("truncated JSON","fixture");
                assertTrue(c.get("previousFailure").toString().contains("JSON_SYNTAX"));
                return response(new Synthesis(List.of("all"),(Report)((List<Map<String,Object>>)c.get("memories")).getFirst().get("memory")));
            });
            new RepositoryAnalysisWorkflow(store,catalog,llm).execute(id,"worker");
            assertEquals("READY",store.get(id).state);assertEquals(3,calls.get());assertEquals(2,summaries.get());
            assertEquals(3,store.get(id).tasks.getFirst().sources.size());verifyNoInteractions(catalog);
        }
    }
    @Test void repeatedMalformedJsonStopsAfterTwoCorrectionsAndKeepsCheckpoint() {
        var fixture=new JpaChainWorkspaceStoreTest();var catalog=mock(RepositoryCatalogClient.class);var llm=mock(FlowModelClient.class);
        when(catalog.inventory(any(),any(),any(),any())).thenReturn(inventory);
        when(llm.repositoryStage(any(),anyMap())).thenReturn(new FlowModelClient.Response("invalid","fixture"));
        try(var app=fixture.open("format_bound_"+UUID.randomUUID())) {
            var store=app.getBean(RepositoryAnalysisStore.class);String id=id(request);store.start(request);store.claim(id,"worker");
            new RepositoryAnalysisWorkflow(store,catalog,llm).execute(id,"worker");
            assertEquals("FAILED",store.get(id).state);assertNotNull(store.get(id).inventory);
            assertTrue(store.get(id).failure.message().contains("JSON_SYNTAX"));verify(llm,times(3)).repositoryStage(any(),anyMap());
        }
    }
    @Test void unknownFieldDiagnosticsSurviveResumeWithoutRepeatingReadsOrCompletedTasks() {
        var fixture=new JpaChainWorkspaceStoreTest();var catalog=mock(RepositoryCatalogClient.class);var llm=mock(FlowModelClient.class);
        var calls=new AtomicInteger();String id=id(request);
        try(var app=fixture.open("shape_resume_"+UUID.randomUUID())) {
            var store=app.getBean(RepositoryAnalysisStore.class);store.start(request);store.claim(id,"first");
            store.update(id,"first",r->{r.inventory=inventory;r.plan=plan();r.tasks=new ArrayList<>(r.plan.tasks().stream().map(TaskRun::new).toList());
                var first=r.tasks.getFirst();first.memory=memory("identity","identity-source");first.state="COMPLETED";
                first.sources.add(new RepositoryCatalogClient.SourceEvidence("identity-source",2,request.commitId(),"identity/Identity.java",1,2,"CODE","class Identity {}",false));
                r.tasks.get(1).sources.add(new RepositoryCatalogClient.SourceEvidence("billing-source",1,request.commitId(),"billing/Billing.java",1,2,"CODE","class Billing {}",false));});
            String taskId=store.get(id).taskId, savedMemory=canonical(store.get(id).tasks.getFirst().memory);
            when(llm.repositoryStage(any(),anyMap())).thenAnswer(inv->{Map<String,Object> c=inv.getArgument(1);
                if(c.get("stage").equals("ANALYZE")) {
                    assertEquals("billing",((Task)c.get("task")).id());
                    int call=calls.incrementAndGet();
                    if(call>1) {
                        assertNotNull(c.get("formatCorrection"));assertTrue(canonical(c.get("formatCorrection")).contains("field#2:summary"));
                        assertFalse(canonical(c).contains("PRIVATE_VALUE"));
                    }
                    if(call<=3)return new FlowModelClient.Response("{\"action\":\"DONE\",\"summary\":\"PRIVATE_VALUE\"}","fixture");
                    return response(new Decision("DONE",null,null,null,null,memory("billing","S1")));
                }
                assertEquals("SYNTHESIZE",c.get("stage"));assertFalse(c.containsKey("formatCorrection"));
                return response(new Synthesis(List.of("identity","billing"),new Report("all",List.of(
                        new ModuleRole("identity","role",List.of("S1")),new ModuleRole("billing","role",List.of("S2"))),List.of(),List.of())));
            });
            var workflow=new RepositoryAnalysisWorkflow(store,catalog,llm);workflow.execute(id,"first");
            var failed=store.get(id);assertEquals("FAILED",failed.state);assertNotNull(failed.lastFormatDiagnostic);
            assertEquals(3,failed.tasks.get(1).toolHistory.stream().filter(e->"FORMAT_REPAIR".equals(e.get("action"))).count());
            assertFalse(canonical(failed).contains("PRIVATE_VALUE"));assertEquals(3,calls.get());
            store.start(request);store.claim(id,"resumed");workflow.execute(id,"resumed");
            var complete=store.get(id);assertEquals("READY",complete.state,()->canonical(complete.failure));
            assertEquals(taskId,complete.taskId);assertEquals(savedMemory,canonical(complete.tasks.getFirst().memory));
            assertEquals(1,complete.tasks.get(1).sources.size());assertNull(complete.lastFormatDiagnostic);verifyNoInteractions(catalog);
        }
    }

}
