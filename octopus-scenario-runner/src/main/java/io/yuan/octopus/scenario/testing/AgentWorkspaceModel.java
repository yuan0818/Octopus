package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.TestingModel.*;
import java.util.*;

/** Durable user conversation and delegations; model output is never an executable tool name or URL. */
public final class AgentWorkspaceModel {
    private AgentWorkspaceModel() {}
    public enum Action { GENERATE_API_DOCS, REVIEW_CODE, DESIGN_CASES, PLAN_FLOW, FILL_FLOW, CHECK_FLOW, GENERATE_CASES, RUN_SCENARIO, OBSERVE_RUN, DIAGNOSE_RUN, ANALYZE_REPOSITORY, QUERY_REPOSITORY, ANALYZE_IMPACT, ASSESS_TEST_COVERAGE, FILL_TEST_GAPS, RUN_REGRESSION, OBSERVE_REGRESSION }
    /** Current built-ins plus legacy IDs needed by saved snapshots and old clients. */
    public enum BuiltinTask {
        GENERATE_API_DOCS("生成API文档","EXPLORE",Action.GENERATE_API_DOCS),
        REVIEW_CODE("代码审查","EXPLORE",Action.REVIEW_CODE),
        CREATE_FLOW("新建链路","CREATE",Action.PLAN_FLOW,Action.FILL_FLOW,Action.CHECK_FLOW,Action.GENERATE_CASES),
        EVOLVE_FLOW("演进链路","EVOLVE",Action.PLAN_FLOW,Action.FILL_FLOW,Action.CHECK_FLOW),
        FILL_FLOW("补全链路","EVOLVE",Action.FILL_FLOW,Action.CHECK_FLOW),
        GENERATE_CASES("生成用例","VERIFY",Action.GENERATE_CASES,Action.GENERATE_API_DOCS,Action.DESIGN_CASES,Action.PLAN_FLOW,Action.FILL_FLOW,Action.CHECK_FLOW),
        RUN_SCENARIO("运行测试","VERIFY",Action.RUN_SCENARIO,Action.OBSERVE_RUN),
        DIAGNOSE_RUN("诊断运行","DIAGNOSE",Action.DIAGNOSE_RUN,Action.OBSERVE_RUN),
        ANALYZE_REPOSITORY("分析仓库","EXPLORE",Action.ANALYZE_REPOSITORY),
        QUERY_REPOSITORY("查询背景","EXPLORE",Action.QUERY_REPOSITORY),
        REGRESSION("精准测试","VERIFY",Action.RUN_REGRESSION,Action.ANALYZE_IMPACT,Action.GENERATE_API_DOCS,Action.ASSESS_TEST_COVERAGE,Action.FILL_TEST_GAPS,Action.OBSERVE_REGRESSION);
        public final String label,intent;
        public final Action primaryAction;
        public final Set<Action> allowedActions;
        BuiltinTask(String label,String intent,Action primaryAction,Action... companions) {
            this.label=label;this.intent=intent;this.primaryAction=primaryAction;
            var actions=EnumSet.of(primaryAction);actions.addAll(List.of(companions));allowedActions=Collections.unmodifiableSet(actions);
        }
    }
    public record ReviewTarget(Long projectId,String className,String methodName) {}
    public record Context(RepositoryPlanningContext.Scope repository,String flowId,Integer flowRevision,
                          String scenarioId,String runId,String environment,String model,String testPointId,String baseCommitId,ReviewTarget reviewTarget) {
        public Context(RepositoryPlanningContext.Scope repository,String flowId,Integer flowRevision,String scenarioId,String runId,String environment,String model,String testPointId,String baseCommitId) {this(repository,flowId,flowRevision,scenarioId,runId,environment,model,testPointId,baseCommitId,null);}
        public Context(RepositoryPlanningContext.Scope repository,String flowId,Integer flowRevision,String scenarioId,String runId,String environment,String model,String testPointId) {this(repository,flowId,flowRevision,scenarioId,runId,environment,model,testPointId,null);}
        public Context(RepositoryPlanningContext.Scope repository,String flowId,Integer flowRevision,String scenarioId,String runId,String environment,String model) {this(repository,flowId,flowRevision,scenarioId,runId,environment,model,null);}
    }
    public record Message(String id,String role,String content,String createdAt,List<String> files,String turnId) {}
    public record TaskPlan(Action action,String goal,String reason) {}
    public record MemoryCandidate(String quote,String sourceMessageId,String replaces) {}
    public record Plan(String intent,String reply,List<TaskPlan> tasks,List<String> memorySuggestions,String skillId,List<MemoryCandidate> projectMemories) {
        public Plan(String intent,String reply,List<TaskPlan> tasks,List<String> memorySuggestions,String skillId) {this(intent,reply,tasks,memorySuggestions,skillId,List.of());}
        public Plan(String intent,String reply,List<TaskPlan> tasks,List<String> memorySuggestions) {this(intent,reply,tasks,memorySuggestions,null);}
    }
    public record Event(String at,String phase,String message) {}
    public record Artifact(String id,String kind,String title,Object data,String createdAt) {}
    public record Memory(String id,String content,Context context,String sourceSessionId,String sourceMessageId,
                         String state,String createdAt,String supersedes,String scope,String kind,List<String> evidenceIds) {
        public Memory(String id,String content,Context context,String sourceSessionId,String sourceMessageId,String state,String createdAt,String supersedes) {
            this(id,content,context,sourceSessionId,sourceMessageId,state,createdAt,supersedes,"VERSION","USER_CONFIRMED",List.of());
        }
        public boolean projectWide() {return "PROJECT".equals(scope);}
    }
    public record MemoryNote(String text,List<String> sourceMessageIds) {}
    public record WorkingSummary(String summary,List<MemoryNote> constraints,List<MemoryNote> decisions,List<MemoryNote> openQuestions) {}
    public record WorkingMemory(String scope,String throughMessageId,int revision,WorkingSummary content,List<String> sourceMessageIds,
                                int inputTokens,int outputTokens,String model,String updatedAt) {}
    public static class Task {
        public String id; public TaskPlan plan; public String state="PENDING",childId,result;
        public boolean executionApproved;
        /** Retry attempt of a read-only tool (code review, repository analysis); 0 for the first attempt. */
        public int attempt;
        public WorkspaceStagePolicy policy;
        public int recoveryAttempts;
        public long retryAfter;
        @com.fasterxml.jackson.annotation.JsonIgnore public ExecutionProfile executionProfile;
        public String executionScenarioId;
        @com.fasterxml.jackson.annotation.JsonIgnore public RegressionBatchService.StartRequest regressionRequest;
        public PrecisionSelection precisionSelection;
    }
    public static class Turn {
        public String id,requestId,requestHash,goal,createdAt;
        public Context context;
        public BuiltinTask builtinTask;
        public io.yuan.octopus.infra.common.AgentCapability skill;
        public String state="QUEUED",phase="PLANNING",error;
        public Map<String,Object> delivery;
        public Plan plan;
        public List<PlanningDocuments.Document> documents=new ArrayList<>();
        public OrderedFlowPlanningService.Candidate draft;
        public List<OrderedFlowPlanningService.Candidate> drafts=new ArrayList<>();
        public List<Task> tasks=new ArrayList<>();
        public List<Memory> recalledMemories=new ArrayList<>();
        public Map<String,Object> memoryContext=new LinkedHashMap<>();
        public List<Event> events=new ArrayList<>();
        public boolean pauseRequested;
        @com.fasterxml.jackson.annotation.JsonIgnore public String owner;
        @com.fasterxml.jackson.annotation.JsonIgnore public long leaseUntil;
    }
    public static class Session {
        public int formatVersion=1;
        public WorkingMemory workingMemory;
        public String id,title,createdAt,updatedAt;
        public long revision;
        public boolean archived;
        public Context context;
        public List<Message> messages=new ArrayList<>();
        public List<PlanningDocuments.Document> documents=new ArrayList<>();
        public List<Turn> turns=new ArrayList<>();
        public List<Artifact> artifacts=new ArrayList<>();
        public OrderedFlowPlanningService.Candidate draft;
        public List<OrderedFlowPlanningService.Candidate> drafts=new ArrayList<>();
        public Map<String,FlowRevision> appliedCases=new LinkedHashMap<>();
        public Flow baseline;
        public FlowRevision applied;
        public Turn current() { return turns.isEmpty()?null:turns.getLast(); }
    }
    public record Summary(String id,String title,String updatedAt,String state,boolean archived,Context context) {}
    public record Create(String id,String title,Context context,Flow draft) {}
    public record Send(String requestId,long revision,String content,Context context,List<PlanningDocuments.Document> documents,BuiltinTask builtinTask,String skillId,Long skillRevision) {
        public Send(String requestId,long revision,String content,Context context,List<PlanningDocuments.Document> documents,BuiltinTask builtinTask) {this(requestId,revision,content,context,documents,builtinTask,null,null);}
        public Send(String requestId,long revision,String content,Context context,List<PlanningDocuments.Document> documents) {this(requestId,revision,content,context,documents,null);}
    }
    public record Command(long revision,String taskId,String title,Boolean archived) {}
    public record Remember(String content,String sourceMessageId,String replaces,String scope) {
        public Remember(String content,String sourceMessageId,String replaces) {this(content,sourceMessageId,replaces,"VERSION");}
    }
}
