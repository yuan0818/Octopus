package io.yuan.octopus.scenario.testing;

import java.util.List;

/** Data returned to the investigator; a missing fact is not a malformed model response. */
final class SourceToolIssue extends IllegalArgumentException {
    record Detail(String code,String target,boolean retryable,String message,List<String> nextActions) {}
    private final Detail detail;
    SourceToolIssue(String code,String target,boolean retryable,String message,List<String> nextActions) {
        super(message);this.detail=new Detail(code,target,retryable,message,List.copyOf(nextActions));
    }
    Detail detail(){return detail;}
    static Detail describe(RuntimeException error,String target) {
        if(error instanceof SourceToolIssue issue)return issue.detail();
        if(error instanceof FlowFailure f) return new Detail(f.code.name(),target,
                f.code==FlowFailure.Code.CONTEXT_UNAVAILABLE || f.code==FlowFailure.Code.MODEL_TIMEOUT || f.code==FlowFailure.Code.MODEL_RATE_LIMIT,
                f.getMessage(),List.of("RETRY"));
        return new Detail("SOURCE_VALIDATION",target,false,error.getMessage()==null?"源码结果未通过校验":error.getMessage(),List.of("LIST_TREE","SEARCH_TEXT","READ_FILE"));
    }
}
