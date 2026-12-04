package io.yuan.octopus.scenario.testing;

import java.util.*;
import java.util.function.Supplier;

/** Shared bounded recovery. The ledger belongs to the checkpoint, never to a retrying worker. */
final class ModelStage {
    static final int TOTAL_FAILURES=12, LOCAL_REPAIRS=2;
    private final String stage;
    private final List<ApiTestPlanningService.ReadEvent> ledger;
    private int localFailures;
    ModelStage(String stage,List<ApiTestPlanningService.ReadEvent> ledger) {this.stage=stage;this.ledger=ledger;}
    void accepted() {localFailures=0;}
    FlowModelClient.Response call(Supplier<FlowModelClient.Response> request) {
        for(int retry=0;;retry++)try {ensureBudget();return request.get();}
        catch(FlowFailure error) {
            if(!WorkspaceStagePolicy.retryable(error) || Thread.currentThread().isInterrupted())throw error;
            record(null,Object.class,error,"TRANSPORT");
            if(retry>=2)throw error;
        }
    }
    <T> T parse(FlowModelClient.Response response,Class<T> type) {return RepositoryModelJson.parse(response,type);}
    boolean repair(FlowModelClient.Response response,Class<?> type,RuntimeException error,String fallback,Map<String,Object> context) {
        String message=Objects.toString(error.getMessage(),"");
        String kind=response!=null && response.outputTruncated()?"OUTPUT_TRUNCATED":
                List.of("JSON_SYNTAX","SCHEMA_FIELD","SCHEMA_TYPE","EMPTY_RESPONSE").stream().filter(message::contains).findFirst().orElse(fallback);
        var detail=record(response,type,error,kind);
        context.put("correction",detail);
        context.put("repairInstruction","只修正被拒动作或小批产物，保留已取得证据和已保存设计项。输出截断时分批 SAVE_ITEMS；不得补造业务事实。");
        return ++localFailures<=LOCAL_REPAIRS && failures()<TOTAL_FAILURES;
    }
    private Map<String,Object> record(FlowModelClient.Response response,Class<?> type,RuntimeException error,String kind) {
        var failure=error instanceof FlowFailure f?f:RepositoryModelJson.invalid(FlowFailure.safeValidationReason(error));
        var detail=new LinkedHashMap<>(RepositoryModelJson.diagnostic(response,type,failure));
        detail.put("schemaVersion","model-stage@1");detail.put("stage",stage);detail.put("category",kind);
        detail.put("attempt",failures()+1);detail.put("checkpoint",TestingJson.hash(List.of(stage,ledger.size())));
        // Rejected text is bounded and remains reference data; it is never executed or accepted as output.
        if(response!=null && response.content()!=null)detail.put("rejectedOutput",response.content().substring(0,Math.min(16000,response.content().length())));
        ledger.add(new ApiTestPlanningService.ReadEvent("MODEL_DIAGNOSTIC",List.of(stage),0,null,detail));
        return detail;
    }
    private long failures() {return ledger.stream().filter(r->"MODEL_DIAGNOSTIC".equals(r.action())).count();}
    private void ensureBudget() {if(failures()>=TOTAL_FAILURES)throw new FlowFailure(FlowFailure.Code.MODEL_RESPONSE_INVALID,null,"MODEL_REPAIR_BUDGET：任务累计修复预算耗尽；已保存证据与产物，请调整任务后继续");}
}
