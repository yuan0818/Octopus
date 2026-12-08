package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.Action;

/** Stage responsibilities are deterministic. Observation is reserved for actual execution evidence. */
public record WorkspaceStagePolicy(String phase,String validator,String completion,boolean observation,boolean automaticRetry) {
    public static WorkspaceStagePolicy of(Action action) {
        return switch(action) {
            case ASSESS_TEST_COVERAGE -> new WorkspaceStagePolicy("EXECUTING","PROPERTY_COVERAGE","基于源码比对输入条件、响应分支和属性预期，保留未知范围",false,true);
            case FILL_TEST_GAPS -> new WorkspaceStagePolicy("EXECUTING","REVIEWED_GAPS","复用已有测试，仅为缺口生成可审阅的用例，保留前置与清理步骤",false,false);
            case GENERATE_API_DOCS -> new WorkspaceStagePolicy("EXECUTING","SOURCE_CONTRACT","逐接口保存有来源的契约，隔离缺口并检查跨模块取证覆盖",false,true);
            case DESIGN_CASES -> new WorkspaceStagePolicy("EXECUTING","DESIGN_EVIDENCE","设计关联真实源码，列明尚未查明的预期和覆盖限制",false,true);
            case PLAN_FLOW -> new WorkspaceStagePolicy("EXECUTING","FLOW_STRUCTURE","接口、依赖与目标版本一致，保留人工配置",false,true);
            case FILL_FLOW -> new WorkspaceStagePolicy("EXECUTING","BINDINGS","参数传递、类型与预期依据通过校验",false,false);
            case GENERATE_CASES -> new WorkspaceStagePolicy("EXECUTING","CANDIDATE","候选经过静态校验，保留不可自动化项及原因",false,false);
            case CHECK_FLOW -> new WorkspaceStagePolicy("VALIDATING","FLOW","逐项检查草稿约束并列出字段级缺口",false,true);
            case RUN_SCENARIO,RUN_REGRESSION -> new WorkspaceStagePolicy("EXECUTING","RUN_IDENTITY","执行已确认的不可变场景，使用稳定幂等标识",false,false);
            case OBSERVE_RUN,OBSERVE_REGRESSION -> new WorkspaceStagePolicy("OBSERVING","EXECUTION_EVIDENCE","对照冻结预期汇总执行器结果，不修改原始判定",true,true);
            case DIAGNOSE_RUN -> new WorkspaceStagePolicy("REVIEWING","DIAGNOSIS_EVIDENCE","诊断引用运行证据，区分确证与假设",false,true);
            case REVIEW_CODE -> new WorkspaceStagePolicy("REVIEWING","REVIEW_REPORT","报告属于目标版本且不是模型失败的占位结果",false,false);
            case ANALYZE_REPOSITORY -> new WorkspaceStagePolicy("EXECUTING","REPOSITORY_EVIDENCE","背景分析保留来源与未确认项",false,false);
            case QUERY_REPOSITORY,ANALYZE_IMPACT -> new WorkspaceStagePolicy("EXECUTING","VERSION_SCOPE","结果来自指定范围和版本",false,true);
        };
    }
    static boolean retryable(RuntimeException error) {
        return error instanceof FlowFailure f && switch(f.code) {
            case MODEL_TIMEOUT,MODEL_RATE_LIMIT,MODEL_UNAVAILABLE,CONTEXT_UNAVAILABLE,QUEUE_BUSY -> true;
            default -> false;
        };
    }
}
