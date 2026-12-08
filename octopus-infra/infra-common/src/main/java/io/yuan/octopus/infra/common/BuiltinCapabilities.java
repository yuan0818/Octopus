package io.yuan.octopus.infra.common;

import java.util.*;

/** Code-owned task definitions and playbooks. Historical task snapshots remain immutable. */
public final class BuiltinCapabilities {
    // Bump when a task's contract or packaged playbook changes.
    public static final long REVISION = 11;
    public static String canonicalId(String id) {
        return id != null && Set.of("CREATE_FLOW", "EVOLVE_FLOW", "FILL_FLOW").contains(id) ? "GENERATE_CASES" : id;
    }
    private BuiltinCapabilities() {}
    public static List<AgentCapability> all() {
        var result=new ArrayList<AgentCapability>();
        add(result,"GENERATE_API_DOCS","生成API文档","跨模块探索源码，生成带参数、响应和依据的 API 文档","EXPLORE","GENERATE_API_DOCS",List.of("GENERATE_API_DOCS"),List.of("repository"),List.of("GENERATE_API_DOCS"),List.of("API_DOCUMENTATION"));
        add(result,"GENERATE_CASES","生成用例","先检查 API 文档，再生成、完善或更新测试用例","VERIFY","GENERATE_CASES",List.of("GENERATE_API_DOCS","DESIGN_CASES","PLAN_FLOW","FILL_FLOW","GENERATE_CASES","CHECK_FLOW"),List.of(),List.of(),List.of("API_DOCUMENTATION","CASES","CHECK"));
        add(result,"RUN_SCENARIO","运行测试","确认执行范围后运行场景并观察结果","VERIFY","RUN_SCENARIO",List.of("RUN_SCENARIO","OBSERVE_RUN"),List.of("scenario","environment"),List.of("RUN_SCENARIO","OBSERVE_RUN"),List.of("RUN","OBSERVATION"));
        add(result,"DIAGNOSE_RUN","诊断运行","依据真实运行证据定位问题","DIAGNOSE","DIAGNOSE_RUN",List.of("OBSERVE_RUN","DIAGNOSE_RUN"),List.of("run"),List.of(),List.of("DIAGNOSIS"));
        add(result,"ANALYZE_REPOSITORY","分析仓库","分析固定版本的业务背景，保留证据和待确认项","EXPLORE","ANALYZE_REPOSITORY",List.of("ANALYZE_REPOSITORY"),List.of("repository"),List.of(),List.of("REPOSITORY"));
        add(result,"QUERY_REPOSITORY","查询背景","查询指定版本已采用的仓库知识","EXPLORE","QUERY_REPOSITORY",List.of("QUERY_REPOSITORY"),List.of("repository"),List.of(),List.of("KNOWLEDGE"));
        add(result,"REGRESSION","精准测试","分析变更、评估属性与行为覆盖、补充缺口用例，确认后执行并汇总证据","VERIFY","RUN_REGRESSION",List.of("ANALYZE_IMPACT","GENERATE_API_DOCS","ASSESS_TEST_COVERAGE","FILL_TEST_GAPS","RUN_REGRESSION","OBSERVE_REGRESSION"),List.of("repository","baseCommit","environment"),List.of("ANALYZE_IMPACT","GENERATE_API_DOCS","ASSESS_TEST_COVERAGE","FILL_TEST_GAPS","RUN_REGRESSION","OBSERVE_REGRESSION"),List.of("IMPACT","API_DOCUMENTATION","PRECISION_COVERAGE","PRECISION_PLAN","REGRESSION"));
        add(result,"REVIEW_CODE","代码审查","审查指定入口的代码与调用链，保存问题证据和建议","EXPLORE","REVIEW_CODE",List.of("REVIEW_CODE"),List.of("repository","reviewTarget"),List.of("REVIEW_CODE"),List.of("REVIEW"));
        return List.copyOf(result);
    }
    private static void add(List<AgentCapability> result,String id,String name,String description,String intent,String primary,List<String> tools,List<String> inputs,List<String> workflow,List<String> outputs) {
        var contract=new AgentCapability.Contract(intent,primary,tools,inputs,workflow,outputs,acceptance(id),6);
        contract.validate();
        result.add(new AgentCapability(id,name,description,REVISION,
            instructions(id),references(id),contract));
    }
    private static String instructions(String id) {
        return BuiltinSkillContent.instructions(id);
    }
    private static String acceptance(String id) {
        return switch(id) {
            case "GENERATE_API_DOCS" -> "文档固定到所选代码版本；参数、响应结构、状态码带有来源，未解析字段明确标记；文档和测试共用同一份不可变契约，不发送业务请求。";
            case "REVIEW_CODE" -> "报告对应选定的仓库版本和入口，保留问题证据、严重级别、建议及覆盖缺口；审查执行完成不等于代码无问题，不自动采纳或修改代码。";
            case "CREATE_FLOW","EVOLVE_FLOW" -> "步骤对应目标版本的真实接口，依赖关系明确，改动与待确认项可审阅；不把草稿说成已执行测试。";
            case "FILL_FLOW" -> "补全结果和静态检查产物齐全；参数与断言有来源，缺口明确；COUNT 聚合值与结果行数的断言含义正确。";
            case "GENERATE_CASES" -> "测试项关联固定仓库版本与源码证据，或关联固定链路与测试点；包含前置条件、步骤、预期与覆盖缺口，不把设计说成已执行。";
            case "RUN_SCENARIO","REGRESSION" -> "运行及观察产物齐全且对应本轮确认范围，完整保留原始判定与证据；错误、跳过及无法判定不可计为通过。";
            case "DIAGNOSE_RUN" -> "诊断引用实际步骤或断言，区分原因假设与确证，列出待补证据和验证建议；原始运行判定保持不变。";
            case "ANALYZE_REPOSITORY","QUERY_REPOSITORY" -> "结论对应固定仓库版本，提供已有证据引用与未确认问题；生成报告与已采用知识区分清楚。";
            default -> throw new IllegalArgumentException("未知默认技能");
        };
    }
    private static List<AgentCapability.Reference> references(String id) {
        return BuiltinSkillContent.references(id);
    }
}
