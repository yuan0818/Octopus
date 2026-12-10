package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

@Service
public class AgentWorkspaceService implements AutoCloseable {
    private final AgentWorkspaceStore store;
    private final FlowModelClient model;
    private final WorkspaceMemory memory;
    private final AgentWorkspaceTools tools;
    private final ExecutorService workers=Executors.newFixedThreadPool(2);
    private final ScheduledExecutorService scheduler=Executors.newSingleThreadScheduledExecutor();
    private final ConcurrentMap<String,String> active=new ConcurrentHashMap<>();
    private volatile boolean closed;
    private final boolean autoDispatch;
    @org.springframework.beans.factory.annotation.Autowired
    public AgentWorkspaceService(AgentWorkspaceStore store,FlowModelClient model,AgentWorkspaceTools tools) {
        this(store,model,tools,true);
    }
    AgentWorkspaceService(AgentWorkspaceStore store,FlowModelClient model,AgentWorkspaceTools tools,boolean autoDispatch) {
        this.store=store;this.model=model;this.tools=tools;this.memory=new WorkspaceMemory(store,model);
        this.autoDispatch=autoDispatch;if(autoDispatch)scheduler.scheduleWithFixedDelay(this::maintain,3,5,TimeUnit.SECONDS);
    }
    @PreDestroy public void close() {closed=true;scheduler.shutdownNow();workers.shutdownNow();}
    /** Read-only tools whose failed child may be started again on resume. */
    static final Set<Action> RETRYABLE=Set.of(Action.REVIEW_CODE,Action.ANALYZE_REPOSITORY);
    static boolean working(Turn turn) {return turn!=null && Set.of("QUEUED","RUNNING").contains(turn.state);}
    private static String now() {return Instant.now().toString();}
    private static String id() {return UUID.randomUUID().toString();}
    private static void version(Session s,long expected) {
        if(s.revision!=expected)throw new org.springframework.dao.OptimisticLockingFailureException("会话已在其他窗口更新，请刷新后重试");
        s.revision++;
    }
    public Session create(Create request) {
        require(request!=null && request.id()!=null && request.id().matches("[a-f0-9-]{36}"),"会话标识无效");
        var context=normalize(request.context());var s=new Session();s.id=request.id();s.title=title(request.title());s.context=context;
        s.createdAt=now();s.updatedAt=s.createdAt;s.baseline=request.draft()!=null?request.draft():tools.baseline(context);
        if(request.draft()!=null) {
            require(canonical(request.draft()).length()<1_000_000 && request.draft().nodes()!=null && request.draft().nodes().size()<=300,"带入的链路草稿无效");
            require(context.flowId()==null || context.flowId().equals(request.draft().flowId()),"草稿与选定链路不一致");
        }
        var result=store.create(s);
        require(canonical(result.context).equals(canonical(context)),"会话标识已用于其他上下文");return result;
    }
    public List<io.yuan.octopus.infra.common.AgentCapability> skills() {return model.workspaceSkills();}
    public Session get(String sessionId) {
        var snapshot=store.get(sessionId);var recovery=tools.recoveredChain(snapshot);
        if(recovery==null)return snapshot;
        return store.update(sessionId,s->{
            if(working(s.current()) || s.archived || s.draft==null || !hash(s.draft).equals(recovery.draftHash()) || s.revision!=snapshot.revision)return;
            var turn=s.turns.stream().filter(t->t.id.equals(recovery.turnId())).findFirst().orElseThrow();
            var task=find(turn,recovery.taskId());if("COMPLETED".equals(task.state))return;
            var candidate=AgentWorkspaceTools.chainCandidate(s,recovery.child());
            task.state="COMPLETED";task.result="补全子任务已恢复完成，源码契约、参数传递和断言已同步到待审阅草稿";
            turn.draft=candidate;s.draft=candidate;s.applied=null;s.revision++;
            s.artifacts.removeIf(a->a.id().equals(task.id));s.artifacts.add(AgentWorkspaceTools.chainArtifact(task,recovery.child()));
            event(turn,"RECOVERED",task.result);
        });
    }
    public Session send(String sessionId,Send request) {
        require(request!=null && request.requestId()!=null && request.requestId().matches("[A-Za-z0-9_-]{16,64}"),"消息缺少请求标识");
        var documents=PlanningDocuments.validate(request.documents());
        String content=request.content()==null?"":request.content().strip();
        require(content.length()<=12000 && (!content.isEmpty() || !documents.isEmpty() || request.builtinTask()!=null || request.skillId()!=null),"请输入目标、选择内置任务或添加参考文件，消息最多 12000 字");
        String goal=!content.isEmpty()?content:request.skillId()!=null?"请结合本轮上下文与参考文件完成所选技能。":request.builtinTask()!=null?"请结合本轮上下文与参考文件完成「"+request.builtinTask().label+"」。":"请结合参考文件梳理业务目标并安排任务。";
        var context=normalize(request.context());
        // Preserve hashes for retries from clients predating built-in task selection.
        String requestHash=hash(request.skillId()!=null?List.of(goal,context,documents,request.skillId(),Objects.toString(request.skillRevision(),"")):request.builtinTask()==null?List.of(goal,context,documents):List.of(goal,context,documents,request.builtinTask()));
        var before=store.get(sessionId);
        var priorTurn=before.turns.stream().filter(t->t.requestId.equals(request.requestId())).findFirst();
        if(priorTurn.isPresent()) {require(priorTurn.get().requestHash.equals(requestHash),"同一消息标识不能用于不同内容");return before;}
        String requestedId=request.skillId()!=null?request.skillId():request.builtinTask()==null?null:request.builtinTask().name();
        String selectedId=io.yuan.octopus.infra.common.BuiltinCapabilities.canonicalId(requestedId);
        var selectedTask=selectedId==null?null:Arrays.stream(BuiltinTask.values()).filter(t->t.name().equals(selectedId)).findFirst().orElse(null);
        var selectedSkill=selectedId==null?null:skills().stream().filter(c->c.id().equals(selectedId)).findFirst()
            .orElseThrow(()->new IllegalArgumentException("任务暂不可用，请重新选择"));
        if(selectedSkill!=null && request.skillRevision()!=null && Objects.equals(requestedId,selectedId))require(selectedSkill.revision()==request.skillRevision(),"任务能力已更新，请刷新页面后重新发送");
        var baseline=Objects.equals(context.flowId(),before.context.flowId()) && Objects.equals(context.flowRevision(),before.context.flowRevision())?before.baseline:tools.baseline(context);
        var updated=store.update(sessionId,s->{
            var prior=s.turns.stream().filter(t->t.requestId.equals(request.requestId())).findFirst();
            if(prior.isPresent()) {require(prior.get().requestHash.equals(requestHash),"同一消息标识不能用于不同内容");return;}
            version(s,request.revision());require(!s.archived,"请先恢复此会话");
            require(!working(s.current()) && (s.current()==null || !"WAITING_EXECUTION".equals(s.current().state)),"请先暂停当前任务，再补充新的目标");
            require(s.turns.size()<100,"当前会话已达 100 轮，请新建会话继续");
            if(!canonical(context).equals(canonical(s.context))) {
                boolean differentFlow=!Objects.equals(context.flowId(),s.context.flowId()) || !Objects.equals(context.flowRevision(),s.context.flowRevision());
                boolean differentRepository=context.flowId()==null && !Objects.equals(context.repository()==null?null:context.repository().repositoryKey(),s.context.repository()==null?null:s.context.repository().repositoryKey());
                s.context=context;s.baseline=baseline;if(differentFlow || differentRepository) {s.draft=null;s.applied=null;}
            }
            validateBuiltinContext(selectedTask,context,s.draft==null?s.baseline:s.draft.flow());
            if(selectedSkill!=null)WorkspaceSkillPolicy.context(selectedSkill,context,s.draft==null?s.baseline:s.draft.flow());
            s.documents=new ArrayList<>(documents);
            var turn=new Turn();turn.id=id();turn.requestId=request.requestId();turn.requestHash=requestHash;turn.goal=goal;turn.context=context;turn.createdAt=now();turn.documents=new ArrayList<>(documents);
            turn.builtinTask=selectedTask;turn.skill=selectedSkill;
            s.turns.add(turn);s.messages.add(new Message(id(),"user",goal,now(),documents.stream().map(PlanningDocuments.Document::name).toList(),turn.id));
            if("新会话".equals(s.title))s.title=goal.substring(0,Math.min(60,goal.length()));
            event(turn,"PLANNING","消息与参考文件已保存，准备规划任务");
        });dispatch(sessionId);return updated;
    }
    public Session command(String sessionId,String action,Command command) {
        require(command!=null,"命令不能为空");
        var updated=store.update(sessionId,s->{
            version(s,command.revision());var t=s.current();
            switch(action) {
                case "rename" -> s.title=title(command.title());
                case "archive" -> {require(!working(t) && (t==null || !"WAITING_EXECUTION".equals(t.state)),"请先暂停任务再归档");s.archived=Boolean.TRUE.equals(command.archived());}
                case "pause" -> {require(t!=null && (working(t) || "WAITING_EXECUTION".equals(t.state)),"当前没有进行中的任务");t.pauseRequested=true;t.state="PAUSED";event(t,"PAUSED","已暂停后续委派；已经发出的专业任务可在任务详情中查看");}
                case "resume" -> {require(!s.archived && t!=null && Set.of("PAUSED","FAILED","NEEDS_INPUT","WAITING_REVIEW").contains(t.state),"当前任务不可继续");
                    t.pauseRequested=false;t.error=null;t.state="QUEUED";
                    if(t.leaseUntil<System.currentTimeMillis()) {t.owner=null;t.leaseUntil=0;}
                    t.tasks.stream().filter(task->"BLOCKED".equals(task.state)).forEach(task->{task.state="PENDING";
                        // A failed read-only child (review, repository analysis) is retried as a new attempt; business
                        // execution keeps its task-scoped idempotency key and is never re-sent.
                        if(RETRYABLE.contains(task.plan.action())) {task.attempt++;task.childId=null;}});
                    event(t,"RESUMED","继续未完成的任务；失败的只读子任务（代码审查、仓库分析）将重新发起，已发出的业务请求不会重放");}
                case "refine-design" -> {
                    require(!s.archived && !working(t) && (t==null || !"WAITING_EXECUTION".equals(t.state)),"请先暂停当前任务再复核设计");
                    require(s.turns.size()<100,"当前会话已达 100 轮，请新建会话继续");
                    var source=s.turns.stream().filter(previous->previous.tasks.stream().anyMatch(task->task.id.equals(command.taskId())
                            && Set.of(Action.DESIGN_CASES,Action.GENERATE_CASES).contains(task.plan.action()) && "COMPLETED".equals(task.state))).findFirst()
                            .orElseThrow(()->new IllegalArgumentException("请选择已完成的源码测试设计"));
                    var original=s.artifacts.stream().filter(a->a.id().equals(command.taskId()) && "CASES".equals(a.kind())).findFirst().orElseThrow();
                    var design=read(canonical(original.data()),ApiTestPlanningService.Result.class);
                    require(design.scope()!=null && design.testItems()!=null && !design.testItems().isEmpty(),"产物不是可复核的源码测试设计");
                    require(canonical(source.context.repository()).equals(canonical(s.context.repository()))
                            && Objects.equals(source.context.environment(),s.context.environment()),"请先恢复测试设计对应的仓库版本与环境");
                    // An explicit read-only continuation keeps its old artifact and source evidence.
                    // It must not expand into flow planning, filling or business execution.
                    var next=new Turn();next.id=id();next.requestId=id();next.context=s.context;next.createdAt=now();next.documents=new ArrayList<>(source.documents);
                    next.goal=source.goal+"\n复核已有测试设计：逐项对照本轮源码原文与已有环境配置，消除可自动查明的待确认项；不要沿用上一稿关于脱敏或缺失的推断。保留真实覆盖限制与业务决策问题，只更新测试设计，不调整链路或执行业务请求。";
                    next.requestHash=hash(List.of(original.id(),next.goal));
                    var task=new Task();task.id=id();task.plan=new TaskPlan(Action.DESIGN_CASES,next.goal,"复核已保存设计与源码证据");next.tasks.add(task);
                    next.plan=new Plan("VERIFY","复核已有测试设计，保留上一稿供对照",List.of(task.plan),List.of(),null);
                    // A new refinement refreshes source representations (including sanitizer changes),
                    // while ordinary failure/resume continues using its in-progress checkpoint.
                    var checkpoint=new ApiTestPlanningService.Result(design.state(),design.reply(),design.scope(),design.testItems(),design.questions(),List.of(),List.of());
                    s.turns.add(next);s.artifacts.add(new Artifact(task.id,"CASES","API 测试设计",checkpoint,now()));
                    s.messages.add(new Message(id(),"user","复核已有测试设计，减少本可自动查明的待确认项",now(),List.of(),next.id));
                    event(next,"PLANNING","保留原稿并刷新源码证据，定向复核测试设计；不安排后续链路操作");
                }
                case "execute" -> {require(!s.archived && t!=null && "WAITING_EXECUTION".equals(t.state),"当前没有待确认的业务执行");
                    var task=t.tasks.stream().filter(x->x.id.equals(command.taskId()) && Set.of(Action.RUN_SCENARIO,Action.RUN_REGRESSION).contains(x.plan.action()) && !"COMPLETED".equals(x.state)).findFirst().orElseThrow(()->new IllegalArgumentException("执行任务已变化"));
                    task.executionApproved=true;t.state="QUEUED";event(t,"EXECUTION_APPROVED","用户已确认本轮测试范围与环境");}
                default -> throw new IllegalArgumentException("未知工作台命令");
            }
        });dispatch(sessionId);return updated;
    }
    public Session apply(String sessionId,long revision) {return apply(sessionId,revision,null);}
    public Session apply(String sessionId,long revision,String flowId) {
        get(sessionId); // Reconcile recovered work before comparing the user's reviewed revision.
        // Hold the session row while applying. The flow store compares the immutable base revision as well.
        return store.update(sessionId,s->{version(s,revision);require(!s.archived && !working(s.current()) && (s.current()==null || s.current().owner==null || s.current().leaseUntil<System.currentTimeMillis()),"请等待当前任务完成后应用草稿");
            if(flowId!=null) {
                var candidate=s.drafts.stream().filter(d->d.flow().flowId().equals(flowId)).findFirst().orElseThrow(()->new IllegalArgumentException("用例草稿已变化"));
                s.draft=candidate;s.applied=s.appliedCases.get(flowId);
            }
            if(s.applied!=null)return;s.applied=tools.apply(s);s.appliedCases.put(s.applied.definition().flowId(),s.applied);
            s.artifacts.add(new Artifact(id(),"APPLIED","已保存链路草稿",Map.of("flowId",s.applied.definition().flowId(),"revision",s.applied.definition().revision()),now()));
            var f=s.applied.definition();s.baseline=f;
            s.draft=new OrderedFlowPlanningService.Candidate(f,s.draft.plan(),s.draft.model(),s.draft.searchedOperationRefs(),s.draft.catalogHash(),s.draft.operations(),s.draft.repository());
            var c=s.context;s.context=new Context(c.repository(),f.flowId(),f.revision(),null,null,c.environment(),c.model(),c.testPointId(),c.baseCommitId());
        });
    }
    public Memory remember(String sessionId,Remember request) {
        var s=store.get(sessionId);require(request!=null && request.content()!=null && !request.content().isBlank() && request.content().length()<=2000,"记忆内容应为 1–2000 字");
        var source=s.messages.stream().filter(m->m.id().equals(request.sourceMessageId())).findFirst().orElseThrow(()->new IllegalArgumentException("记忆需要当前会话中的来源消息"));
        var context=s.turns.stream().filter(t->Objects.equals(t.id,source.turnId())).map(t->t.context).findFirst().orElse(s.context);
        String scope=Objects.toString(request.scope(),"VERSION");require(Set.of("PROJECT","VERSION").contains(scope),"记忆范围无效");
        if("PROJECT".equals(scope))require(WorkspaceMemory.durableRule(request.content()),"项目通用记忆只保存明确的长期规则，运行值和版本事实应留在当前范围");
        return store.remember(new Memory(id(),request.content().strip(),context,sessionId,source.id(),"CONFIRMED",now(),request.replaces(),scope,"USER_CONFIRMED",List.of(source.id())));
    }
    private static String title(String value) {if(value==null || value.isBlank())return "新会话";require(value.length()<=160,"会话名称最多 160 字");return value.strip();}
    static Context normalize(Context c) {
        if(c==null)return new Context(null,null,null,null,null,"test",null);
        for(String value:Arrays.asList(c.flowId(),c.scenarioId(),c.runId(),c.environment(),c.model(),c.testPointId(),c.baseCommitId()))require(value==null || value.length()<=200,"上下文标识过长");
        if(c.repository()!=null) {var r=c.repository();require(r.repositoryKey()!=null && r.repositoryKey().length()<=1000 && r.branch()!=null && r.branch().length()<=200 && r.commitId()!=null && r.commitId().length()<=40,"仓库范围无效");}
        return new Context(c.repository()!=null && !c.repository().repositoryKey().isBlank()?c.repository():null,blank(c.flowId()),c.flowRevision(),blank(c.scenarioId()),blank(c.runId()),blank(c.environment()),blank(c.model()),blank(c.testPointId()),blank(c.baseCommitId()),c.reviewTarget());
    }
    private static String blank(String text) {return text==null || text.isBlank()?null:text;}
    private void maintain() {
        if(closed)return;
        try {
            active.forEach((sessionId,owner)->{try {store.update(sessionId,s->{s.turns.stream().filter(t->owner.equals(t.owner)).forEach(t->t.leaseUntil=System.currentTimeMillis()+45000);});}catch(RuntimeException ignored){}});
            store.pending().forEach(this::dispatch);
        } catch(RuntimeException e) {org.slf4j.LoggerFactory.getLogger(getClass()).debug("Agent workspace recovery deferred: {}",e.getClass().getSimpleName());}
    }
    private void dispatch(String sessionId) {
        if(closed || !autoDispatch || active.size()>=2)return;String owner=id();if(active.putIfAbsent(sessionId,owner)!=null)return;
        workers.submit(()->{try {advance(sessionId,owner);}finally {active.remove(sessionId,owner);}});
    }
    void advance(String sessionId,String owner) {
        String[] turnId={null};
        try {
            var s=store.update(sessionId,current->{var t=current.current();
                if(current.archived || !working(t) || t.owner!=null && t.leaseUntil>System.currentTimeMillis())return;
                t.owner=owner;t.leaseUntil=System.currentTimeMillis()+45000;t.state="RUNNING";turnId[0]=t.id;
            });
            if(turnId[0]==null)return;
            var turn=s.current();
            if(turn.plan==null) {
                if(turn.builtinTask==BuiltinTask.GENERATE_CASES || turn.builtinTask==BuiltinTask.GENERATE_API_DOCS) {
                    var focused=tools.focus(turn.context,turn.goal);
                    if(focused!=null)turn.context=focused;
                }
                var facts=tools.projectFacts(turn.context);
                if(facts!=null)store.synchronizeFacts(turn.context,facts);
                var memories=recall(s,turn);
                var plan=plan(s,turn,memories);
                var captured=memory.capture(s,turn,plan);
                if(!captured.isEmpty()) {memories=recall(s,turn);turn.recalledMemories=memories;turn.memoryContext.put("projectMemory",memories);}
                var selectedMemories=memories;
                var memoryContext=WorkspaceMemory.checkpoint(turn.memoryContext);
                var selectedSkill=turn.skill;
                var selectedContext=turn.context;
                store.update(sessionId,current->{var t=owned(current,turnId[0],owner);t.plan=plan;t.skill=selectedSkill;t.context=selectedContext;t.recalledMemories=selectedMemories;t.memoryContext=memoryContext;
                    for(var item:plan.tasks()) {var task=new Task();task.id=id();task.plan=item;task.policy=WorkspaceStagePolicy.of(item.action());t.tasks.add(task);}
                    current.messages.add(new Message(id(),"assistant",plan.reply(),now(),List.of(),t.id));
                    event(t,"PLANNING","已制定 "+plan.tasks().size()+" 项任务");
                });
            }
            for(int step=0;step<7;step++) {
                s=store.get(sessionId);turn=s.current();if(!Objects.equals(turn.id,turnId[0]) || turn.pauseRequested || !working(turn))return;
                var task=turn.tasks.stream().filter(t->!"COMPLETED".equals(t.state)).findFirst().orElse(null);
                if(task==null) {finish(sessionId,turnId[0],owner);return;}
                if(task.retryAfter>System.currentTimeMillis())return;
                if(Set.of(Action.ANALYZE_IMPACT,Action.RUN_REGRESSION).contains(task.plan.action()) && task.regressionRequest==null) {
                    var request=tools.prepareRegression(s,turn,task); final String regressionTaskId=task.id;
                    s=store.update(sessionId,current->{var t=owned(current,turnId[0],owner);find(t,regressionTaskId).regressionRequest=request;});
                    turn=s.current();task=find(turn,regressionTaskId);
                }
                if(task.plan.action()==Action.RUN_REGRESSION && PrecisionTestWorkflow.enabled(turn) && task.precisionSelection==null) {
                    var frozen=tools.preparePrecisionSelection(s,turn);String selectedTask=task.id;
                    s=store.update(sessionId,current->{var t=owned(current,turnId[0],owner);find(t,selectedTask).precisionSelection=frozen;});
                    turn=s.current();task=find(turn,selectedTask);
                }
                if(Set.of(Action.RUN_SCENARIO,Action.RUN_REGRESSION).contains(task.plan.action()) && !task.executionApproved) {
                    store.update(sessionId,current->{var t=owned(current,turnId[0],owner);t.state="WAITING_EXECUTION";t.phase="EXECUTING";
                        event(t,"WAITING_EXECUTION","即将发送业务请求，等待用户确认环境与执行范围");});return;
                }
                if(task.plan.action()==Action.RUN_SCENARIO && task.executionProfile==null) {
                    var profile=tools.executionProfile(s,turn);
                    final String executionTaskId=task.id;
                    s=store.update(sessionId,current->{var t=owned(current,turnId[0],owner);var selected=find(t,executionTaskId);selected.executionProfile=profile;selected.executionScenarioId=t.context.scenarioId();});
                    turn=s.current();task=find(turn,task.id);
                }
                final String taskId=task.id;
                store.update(sessionId,current->{var t=owned(current,turnId[0],owner);var selected=find(t,taskId);
                    selected.policy=WorkspaceStagePolicy.of(selected.plan.action());t.phase=selected.policy.phase();
                    if("PENDING".equals(selected.state))event(t,t.phase,selected.plan.goal());selected.state="RUNNING";
                });
                if(turn.skill!=null)WorkspaceSkillPolicy.plan(turn.skill,turn.plan);
                var result=tools.execute(s,turn,task,artifact->store.update(sessionId,current->{
                    owned(current,turnId[0],owner);current.artifacts.removeIf(a->a.id().equals(artifact.id()));current.artifacts.add(artifact);
                }));
                WorkspaceSkillPolicy.result(turn.skill,task,result);
                store.update(sessionId,current->{var t=owned(current,turnId[0],owner);var selected=find(t,taskId);
                    selected.childId=result.childId();selected.result=result.summary();selected.state=!result.done()?"RUNNING":result.needsInput()?"BLOCKED":"COMPLETED";
                    if(result.artifact()!=null) {current.artifacts.removeIf(a->a.id().equals(result.artifact().id()));current.artifacts.add(result.artifact());}
                    if(result.draft()!=null) {t.draft=result.draft();if(current.current().id.equals(t.id)) {current.draft=result.draft();current.applied=null;}}
                    if(result.artifact()!=null && result.artifact().data() instanceof Map<?,?> data && "CASE_SET".equals(data.get("format")))t.delivery=new LinkedHashMap<>((Map<String,Object>)data);
                    if(result.drafts()!=null) {t.drafts=new ArrayList<>(result.drafts());current.drafts=new ArrayList<>(result.drafts());}
                    t.memoryContext.put("runtimeContext",WorkspaceMemory.runtime(current,t));
                    if(result.done())event(t,t.phase,result.summary());
                    if(result.needsInput()) {t.state=selected.plan.action()==Action.FILL_TEST_GAPS?"WAITING_REVIEW":"NEEDS_INPUT";current.messages.add(new Message(id(),"assistant",result.summary(),now(),List.of(),t.id));}
                });
                if(!result.done() || result.needsInput())return;
            }
        } catch(RuntimeException e) {
            if(turnId[0]!=null)try {store.update(sessionId,s->{var t=s.turns.stream().filter(x->x.id.equals(turnId[0])).findFirst().orElse(null);if(t==null || !owner.equals(t.owner))return;
                String error=e instanceof FlowFailure f?f.getMessage():e instanceof IllegalArgumentException?e.getMessage():"任务暂时未完成，可以继续重试；已保存的消息和产物仍然保留";
                var failed=t.tasks.stream().filter(task->"RUNNING".equals(task.state)).findFirst().orElse(null);
                if(!t.pauseRequested && failed!=null && WorkspaceStagePolicy.of(failed.plan.action()).automaticRetry()
                        && WorkspaceStagePolicy.retryable(e) && failed.recoveryAttempts<2) {
                    failed.recoveryAttempts++;failed.retryAfter=System.currentTimeMillis()+5000L*failed.recoveryAttempts;
                    failed.state="PENDING";t.state="QUEUED";event(t,"RECOVERING","临时读取或模型故障，保留检查点后自动重试（"+failed.recoveryAttempts+"/2）");return;
                }
                t.error=error;if(!t.pauseRequested)t.state="FAILED";event(t,"FAILED",error);
            });}catch(RuntimeException ignored){}
        } finally {
            if(turnId[0]!=null)try {store.update(sessionId,s->{var t=s.turns.stream().filter(x->x.id.equals(turnId[0])).findFirst().orElse(null);if(t!=null && owner.equals(t.owner)) {t.owner=null;t.leaseUntil=0;}});}catch(RuntimeException ignored){}
        }
    }
    private Plan plan(Session s,Turn turn,List<Memory> memories) {
        var context=new LinkedHashMap<String,Object>();context.put("goal",turn.goal);context.put("context",turn.context);context.put("documents",turn.documents);
        if(turn.builtinTask!=null)context.put("builtinTask",Map.of("id",turn.builtinTask.name(),"label",turn.builtinTask.label,
                "intent",turn.builtinTask.intent,"primaryAction",turn.builtinTask.primaryAction,"allowedActions",turn.builtinTask.allowedActions));
        context.put("currentFlow",s.draft==null?s.baseline:s.draft.flow());
        context.put("artifacts",s.artifacts.stream().skip(Math.max(0,s.artifacts.size()-6)).map(a->{
            var entry=new LinkedHashMap<String,Object>();entry.put("artifact",planningArtifact(a));
            var source=s.turns.stream().filter(t->t.tasks.stream().anyMatch(task->task.id.equals(a.id()))).findFirst();
            entry.put("sourceContext",source.map(t->t.context).orElse(null));
            entry.put("sameContext",source.map(t->canonical(t.context).equals(canonical(turn.context))).orElse(false));return entry;
        }).toList());
        var catalog=turn.skill==null?skills():List.of(turn.skill);
        context.put("skills",catalog.stream().map(io.yuan.octopus.infra.common.AgentCapability::summary).toList());
        turn.recalledMemories=memories;
        if(turn.skill!=null) {context.put("selectedSkill",turn.skill.summary());context.put("skillGuidance",turn.skill.guidance(turn.goal));}
        context.put("memory",memory.prepare(s,turn,memories,context));
        if(turn.skill!=null && !turn.skill.execution().workflow().isEmpty()) {
            WorkspaceSkillPolicy.context(turn.skill,turn.context,s.draft==null?s.baseline:s.draft.flow());
            var fixed=new Plan(turn.skill.execution().intent(),"按「"+turn.skill.name()+"」的步骤执行，逐步保存产物与证据。",
                turn.skill.execution().workflow().stream().map(a->new TaskPlan(Action.valueOf(a),turn.goal.substring(0,Math.min(2000,turn.goal.length())),"任务步骤："+turn.skill.name())).toList(),List.of(),turn.skill.id());
            return WorkspaceSkillPolicy.plan(turn.skill,validatePlan(canonical(fixed)));
        }
        for(int attempt=0;attempt<3;attempt++) {
            if(turn.skill!=null) {
                context.put("selectedSkill",turn.skill.summary());context.put("skillGuidance",turn.skill.guidance(turn.goal));
            }
            require(WorkspaceMemory.tokens(context)<=((Number)((Map<?,?>)turn.memoryContext.get("budget")).get("inputTokens")).intValue(),"规划请求超过模型输入预算，原始记忆已保留");
            var response=model.workspacePlan(turn.context.model(),context);
            try {
                var proposed=validatePlan(response.content());
                if(turn.skill==null && !proposed.tasks().isEmpty()) {
                    require(proposed.skillId()!=null,"委派任务必须匹配目录中的任务标识");
                    turn.skill=catalog.stream().filter(c->c.id().equals(proposed.skillId())).findFirst().orElseThrow(()->new IllegalArgumentException("所选任务不在可用目录中"));
                    if(Set.of("GENERATE_CASES","GENERATE_API_DOCS").contains(turn.skill.id())) {
                        var focused=tools.focus(turn.context,turn.goal);
                        if(focused!=null){turn.context=focused;context.put("context",focused);}
                    }
                    WorkspaceSkillPolicy.context(turn.skill,turn.context,s.draft==null?s.baseline:s.draft.flow());
                    if(!turn.skill.execution().workflow().isEmpty())return plan(s,turn,memories);
                    continue; // Load only the chosen skill's full instructions before planning its work.
                }
                if(turn.skill!=null) {
                    WorkspaceSkillPolicy.context(turn.skill,turn.context,s.draft==null?s.baseline:s.draft.flow());
                    return WorkspaceSkillPolicy.plan(turn.skill,WorkspaceCaseGeneration.arrange(s,turn,proposed));
                }
                return proposed;
            } catch(IllegalArgumentException e) {if(attempt==2)throw e;context.put("formatError",e.getMessage());}
        }
        throw new IllegalStateException("任务规划未完成");
    }
    static Plan validatePlan(String content) {
        require(content!=null && content.length()<=40000,"任务计划超过限制");Plan plan;
        try {plan=read(content.strip().replaceFirst("^```(?:json)?\\s*","").replaceFirst("\\s*```$",""),Plan.class);}
        catch(RuntimeException e) {throw new IllegalArgumentException("任务计划必须是指定的 JSON 结构");}
        require(plan!=null && plan.intent()!=null && Set.of("CREATE","EVOLVE","VERIFY","DIAGNOSE","EXPLORE").contains(plan.intent())
                && plan.reply()!=null && !plan.reply().isBlank() && plan.reply().length()<=6000 && plan.tasks()!=null && plan.tasks().size()<=6
                && plan.memorySuggestions()!=null && plan.memorySuggestions().size()<=5,"任务计划结构无效");
        require(plan.tasks().stream().allMatch(t->t!=null && t.action()!=null && t.goal()!=null && !t.goal().isBlank() && t.goal().length()<=2000 && t.reason()!=null && t.reason().length()<=2000),"任务委派内容无效");
        require(plan.memorySuggestions().stream().allMatch(m->m!=null && !m.isBlank() && m.length()<=2000),"记忆候选无效");
        require(plan.tasks().stream().filter(t->Set.of(Action.RUN_SCENARIO,Action.RUN_REGRESSION).contains(t.action())).count()<=1,"每轮最多委派一次真实业务执行");return plan;
    }
    static Artifact planningArtifact(Artifact artifact) {
        if(!"CASES".equals(artifact.kind()))return artifact;
        var json=com.google.gson.JsonParser.parseString(canonical(artifact.data()));
        if(!json.isJsonObject() || !json.getAsJsonObject().has("testItems"))return artifact;
        var data=json.getAsJsonObject();
        if(data.has("sources") && data.get("sources").isJsonArray())data.addProperty("sourceCount",data.remove("sources").getAsJsonArray().size());
        return new Artifact(artifact.id(),artifact.kind(),artifact.title(),data,artifact.createdAt());
    }
    static void validateBuiltinContext(BuiltinTask task,Context c,TestingModel.Flow flow) {
        if(task==null)return;
        if(c.repository()!=null)require(c.repository().branch()!=null && !c.repository().branch().isBlank()
                && c.repository().commitId()!=null && c.repository().commitId().matches("[a-fA-F0-9]{40}"),"请在任务上下文中选择完整的分支和提交");
        boolean hasFlow=flow!=null && !flow.nodes().isEmpty();
        switch(task) {
            case REVIEW_CODE -> AgentCodeReview.validate(c);
            case REGRESSION -> AgentRegressionWorkflow.validate(c);
            case GENERATE_API_DOCS,CREATE_FLOW,ANALYZE_REPOSITORY,QUERY_REPOSITORY -> require(c.repository()!=null && c.repository().repositoryKey()!=null && !c.repository().repositoryKey().isBlank(),"请在任务上下文中选择仓库、分支和提交");
            case EVOLVE_FLOW,FILL_FLOW -> require(hasFlow,"请在任务上下文中选择已有链路，或先规划链路草稿");
            case GENERATE_CASES -> require(c.repository()!=null || hasFlow,"请选择仓库版本或已有流程草稿");
            case RUN_SCENARIO -> require(c.scenarioId()!=null && !c.scenarioId().isBlank(),"请在任务上下文中选择测试场景");
            case DIAGNOSE_RUN -> require(c.runId()!=null && !c.runId().isBlank(),"请在任务上下文中选择运行记录");
        }
        if(task==BuiltinTask.CREATE_FLOW)require(!hasFlow,"已有链路请使用 @演进链路；新建链路请开启新会话或取消关联链路");
        if(task==BuiltinTask.FILL_FLOW || task==BuiltinTask.RUN_SCENARIO)require(c.environment()!=null && !c.environment().isBlank(),"请在任务上下文中填写执行环境");
    }
    private List<Memory> recall(Session s,Turn turn) {
        var candidates=store.memories(turn.context,false);
        var words=new HashSet<String>();var text=(turn.goal+" "+s.title).toLowerCase(Locale.ROOT);
        var matcher=java.util.regex.Pattern.compile("[a-z0-9_]{2,}|[\\p{IsHan}]{2,}").matcher(text);
        while(matcher.find()) {String word=matcher.group();words.add(word);if(word.codePoints().allMatch(cp->Character.UnicodeScript.of(cp)==Character.UnicodeScript.HAN))for(int i=0;i+1<word.length();i++)words.add(word.substring(i,i+2));}
        var ranked=candidates.stream().sorted(Comparator.<Memory>comparingLong(m->words.stream().filter(w->m.content().toLowerCase(Locale.ROOT).contains(w)).count()).reversed()
                .thenComparingInt(m->m.projectWide()?0:1)).toList();
        int budget=io.yuan.octopus.infra.common.ModelContextLimits.inputTokens(model.inputTokenBudget(turn.context.model()))/4;
        var selected=new ArrayList<Memory>();int used=0;
        for(var item:ranked) {int cost=WorkspaceMemory.tokens(item);if(used+cost<=budget) {selected.add(item);used+=cost;}}
        return List.copyOf(selected);
    }
    private void finish(String sessionId,String turnId,String owner) {
        store.update(sessionId,s->{var t=owned(s,turnId,owner);WorkspaceSkillPolicy.finish(s,t);t.state="READY";t.phase="COMPLETED";event(t,"READY",t.delivery==null?"本轮任务完成，产物与证据已保存":"编排结束；"+t.delivery.get("reviewable")+" / "+t.delivery.get("total")+" 项可审阅，尚未执行");
            if(!t.tasks.isEmpty())s.messages.add(new Message(id(),"assistant",String.join("\n\n",t.tasks.stream().map(task->task.result==null?task.plan.goal():task.result).toList()).substring(0,Math.min(6000,String.join("\n\n",t.tasks.stream().map(task->task.result==null?task.plan.goal():task.result).toList()).length())),now(),List.of(),t.id));
        });
    }
    private static Turn owned(Session s,String turnId,String owner) {var t=s.turns.stream().filter(turn->turn.id.equals(turnId)).findFirst().orElse(null);require(t!=null && Objects.equals(t.owner,owner),"任务已切换，旧结果未应用");return t;}
    private static Task find(Turn t,String id) {return t.tasks.stream().filter(task->task.id.equals(id)).findFirst().orElseThrow();}
    private static void event(Turn t,String phase,String message) {t.events.add(new Event(now(),phase,message));if(t.events.size()>200)t.events.removeFirst();}
}
