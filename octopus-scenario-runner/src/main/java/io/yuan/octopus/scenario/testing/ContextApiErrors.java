package io.yuan.octopus.scenario.testing;

import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import org.springframework.dao.OptimisticLockingFailureException;
import java.util.Map;

@RestControllerAdvice(assignableTypes = {AgentWorkspaceController.class, ProjectContextController.class, FlowSuggestionController.class, FlowChainController.class, VerificationController.class, OrderedFlowPlanningController.class, ApiDocumentationController.class, CaseCandidateController.class})
public class ContextApiErrors {
    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public ResponseEntity<?> unreadable() { return ResponseEntity.badRequest().body(Map.of("message", "请求格式无效，请检查任务类型和字段格式")); }
    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public ResponseEntity<?> uploadTooLarge() { return ResponseEntity.status(413).body(Map.of("message", "文件过大，规划附件每个最多 5 MB")); }
    @ExceptionHandler(FlowFailure.class) public ResponseEntity<?> detail(FlowFailure e) { return ResponseEntity.status(503).body(e.detail("REQUEST",null)); }
    @ExceptionHandler(org.springframework.dao.DataAccessException.class) public ResponseEntity<?> storage() { return detail(new FlowFailure(FlowFailure.Code.STORAGE_UNAVAILABLE)); }
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<?> invalid(IllegalArgumentException e) { return ResponseEntity.badRequest().body(Map.of("message", e.getMessage())); }
    @ExceptionHandler(OptimisticLockingFailureException.class) public ResponseEntity<?> conflict() { return ResponseEntity.status(409).body(Map.of("message", "配置已更新，请刷新后重试")); }
    @ExceptionHandler(IllegalStateException.class) public ResponseEntity<?> unavailable(IllegalStateException e) { return ResponseEntity.status(503).body(Map.of("message", e.getMessage())); }
    @ExceptionHandler(Exception.class) public ResponseEntity<?> failure() { return ResponseEntity.status(500).body(Map.of("message", "服务暂时无法完成请求，请稍后重试")); }
}
