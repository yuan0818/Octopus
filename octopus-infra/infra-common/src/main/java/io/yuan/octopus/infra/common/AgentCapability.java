package io.yuan.octopus.infra.common;

import java.util.*;

/** Versioned, executable skill snapshot shared by the catalog and workspace. */
public record AgentCapability(String id, String name, String description, long revision,
                              String instructions, List<Reference> references, Contract execution) {
    public record Reference(String title, String content, String type) {}
    public record Tool(String id, String label, String artifact, boolean requiresApproval) {}
    public static final List<Tool> TOOLS = List.of(
        new Tool("GENERATE_API_DOCS","检查并生成 API 文档","API_DOCUMENTATION",false),
        new Tool("DESIGN_CASES","读取源码与设计测试","CASES",false),
        new Tool("REVIEW_CODE","代码审查","REVIEW",false), new Tool("PLAN_FLOW","规划链路","FLOW",false), new Tool("FILL_FLOW","补全链路","CHAIN",false),
        new Tool("CHECK_FLOW","校验链路","CHECK",false), new Tool("GENERATE_CASES","生成用例","CASES",false),
        new Tool("RUN_SCENARIO","运行测试","RUN",true), new Tool("OBSERVE_RUN","观察运行","OBSERVATION",false),
        new Tool("DIAGNOSE_RUN","诊断运行","DIAGNOSIS",false), new Tool("ANALYZE_REPOSITORY","分析仓库背景","REPOSITORY",false),
        new Tool("QUERY_REPOSITORY","查询仓库背景","KNOWLEDGE",false), new Tool("ANALYZE_IMPACT","分析变更影响","IMPACT",false),
        new Tool("ASSESS_TEST_COVERAGE","评估变更测试覆盖","PRECISION_COVERAGE",false), new Tool("FILL_TEST_GAPS","补充缺口用例","PRECISION_PLAN",false),
        new Tool("RUN_REGRESSION","执行回归","REGRESSION",true), new Tool("OBSERVE_REGRESSION","观察回归","REGRESSION",false));
    public static final Set<String> INPUTS = Set.of("repository","flow","savedFlow","scenario","run","environment","baseCommit","reviewTarget");
    public record Contract(String intent, String primaryAction, List<String> allowedActions,
                           List<String> requiredContext, List<String> workflow,
                           List<String> expectedArtifacts, String acceptanceCriteria, int maxSteps) {
        public Contract {
            allowedActions = allowedActions == null ? List.of() : List.copyOf(allowedActions);
            requiredContext = requiredContext == null ? List.of() : List.copyOf(requiredContext);
            workflow = workflow == null ? List.of() : List.copyOf(workflow);
            expectedArtifacts = expectedArtifacts == null ? List.of() : List.copyOf(expectedArtifacts);
            acceptanceCriteria = acceptanceCriteria == null ? "" : acceptanceCriteria;
        }
        public void validate() {
            check(Set.of("CREATE","EVOLVE","VERIFY","DIAGNOSE","EXPLORE").contains(Objects.toString(intent,"")),"请选择任务意图");
            var known = TOOLS.stream().map(Tool::id).toList();
            check(!allowedActions.isEmpty() && known.containsAll(allowedActions) && new HashSet<>(allowedActions).size()==allowedActions.size(),"可用工具包含未知项或重复项");
            check(allowedActions.contains(primaryAction),"主要工具必须在可用工具范围内");
            check(INPUTS.containsAll(requiredContext),"所需上下文包含未知项");
            check(maxSteps>=1 && maxSteps<=6,"每轮最多执行 1–6 个步骤");
            check(workflow.size()<=maxSteps && allowedActions.containsAll(workflow),"工作流超出步骤上限或工具范围");
            check(workflow.isEmpty() || workflow.contains(primaryAction),"工作流必须包含主要工具");
            if(!workflow.isEmpty())validateOrder(workflow);
            for(String run:List.of("RUN_SCENARIO","RUN_REGRESSION"))if(allowedActions.contains(run)) {
                check(allowedActions.contains(run.equals("RUN_SCENARIO")?"OBSERVE_RUN":"OBSERVE_REGRESSION"),"执行工具必须同时允许观察结果");
                if(run.equals("RUN_REGRESSION"))check(allowedActions.contains("ANALYZE_IMPACT"),"回归执行需要变更影响分析工具");
            }
            check(workflow.stream().filter(a->tool(a).requiresApproval()).count()<=1,"每轮最多一次真实业务执行");
            var outputs=allowedActions.stream().map(a->tool(a).artifact()).toList();
            check(!expectedArtifacts.isEmpty() && outputs.containsAll(expectedArtifacts),"预期产物必须由所选工具生成");
            check(workflow.isEmpty() || workflow.stream().map(a->tool(a).artifact()).toList().containsAll(expectedArtifacts),"工作流无法生成全部预期产物");
            check(!acceptanceCriteria.isBlank() && acceptanceCriteria.length()<=4000,"请填写 1–4000 字的验收要求");
        }
    }
    public static void validateOrder(List<String> actions) {
        if(actions.contains("ASSESS_TEST_COVERAGE") || actions.contains("FILL_TEST_GAPS")) {
            var stages=List.of("ANALYZE_IMPACT","GENERATE_API_DOCS","ASSESS_TEST_COVERAGE","FILL_TEST_GAPS","RUN_REGRESSION","OBSERVE_REGRESSION");
            int previous=-1;
            for(String stage:stages) {int index=actions.indexOf(stage);check(index>previous,"精准测试需要按影响分析、契约检查、覆盖评估、缺口补充、执行、汇总的顺序推进");previous=index;}
        }
        for(String run:List.of("RUN_SCENARIO","RUN_REGRESSION"))if(actions.contains(run)) {
            String observe=run.equals("RUN_SCENARIO")?"OBSERVE_RUN":"OBSERVE_REGRESSION";
            check(actions.lastIndexOf(observe)>actions.indexOf(run),"执行后必须安排结果观察");
            if(run.equals("RUN_REGRESSION"))check(actions.indexOf("ANALYZE_IMPACT")>=0 && actions.indexOf("ANALYZE_IMPACT")<actions.indexOf(run),"回归执行前需要分析影响");
        }
    }
    public static Tool tool(String id) {return TOOLS.stream().filter(t->t.id().equals(id)).findFirst().orElseThrow(()->new IllegalArgumentException("未知工具："+id));}
    private static void check(boolean valid,String message) {if(!valid)throw new IllegalArgumentException(message);}
    /** Discovery only exposes metadata. Full instructions are loaded after selecting a skill. */
    public Map<String,Object> summary() {return Map.of("id",id,"name",name,"description",Objects.toString(description,""),"revision",revision,"execution",execution);}
    public String guidance(String goal) {
        StringBuilder text=new StringBuilder(Objects.toString(instructions,""));
        if(references!=null) {
            String query=Objects.toString(goal,"").toLowerCase(Locale.ROOT);
            references.stream().sorted(Comparator.comparingInt((Reference r)->score(query,r.title())).reversed())
                .limit(3).forEach(r->{if(text.length()<24000)text.append("\n参考资料：").append(r.title()).append("\n")
                    .append(r.content(),0,Math.min(r.content().length(),8000));});
        }
        return text.substring(0,Math.min(24000,text.length()));
    }
    private static int score(String query,String title) {return (int)Arrays.stream(title.toLowerCase(Locale.ROOT).split("[\\s、，,]+"))
        .filter(w->!w.isBlank() && query.contains(w)).count();}
}
