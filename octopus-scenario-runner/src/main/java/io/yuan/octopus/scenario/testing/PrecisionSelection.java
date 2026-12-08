package io.yuan.octopus.scenario.testing;

import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;

/** Server-built immutable selection shown before execution and persisted with the batch. */
public record PrecisionSelection(String digest,List<Long> projectIds,String branch,String baseCommitId,String targetCommitId,
                                 String environment,BusinessTestImpactBridge.Impact impact,Map<String,String> flowHashes,
                                 Map<String,Object> assessment) {
    static PrecisionSelection create(RegressionBatchService.StartRequest request,BusinessTestImpactBridge.Impact impact,
                                     Map<String,String> hashes,Map<String,Object> assessment) {
        var draft=new PrecisionSelection("",request.projectIds(),request.branch(),request.baseCommitId(),request.targetCommitId(),request.environment(),impact,hashes,assessment);
        return new PrecisionSelection(draft.fingerprint(),List.copyOf(request.projectIds()),request.branch(),request.baseCommitId(),request.targetCommitId(),request.environment(),impact,Map.copyOf(hashes),Map.copyOf(assessment));
    }
    private String fingerprint(){return hash(List.of(projectIds,branch,baseCommitId,targetCommitId,environment,impact,flowHashes,assessment));}
    void validate(List<Long> projects,String branch,String base,String target,String environment) {
        require(digest!=null && digest.equals(fingerprint()),"精准测试选择快照校验失败");
        require(new HashSet<>(projectIds).equals(new HashSet<>(projects)) && this.branch.equals(branch) && baseCommitId.equalsIgnoreCase(base)
                && targetCommitId.equalsIgnoreCase(target) && this.environment.equals(environment),"精准测试确认范围与执行请求不一致");
        require(impact.testPoints().stream().allMatch(p->flowHashes.containsKey(p.flowId()+"@"+p.flowRevision())),"精准测试缺少固定用例版本");
    }
    boolean incomplete(){return !Boolean.TRUE.equals(assessment.get("complete"));}
}
