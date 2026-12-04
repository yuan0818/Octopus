package io.yuan.octopus.service;
import com.github.javaparser.StaticJavaParser;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
class ModelSourceSanitizerTest {
    @Test void preservesWhetherConfigurationDefaultsExistWithoutRevealingTheirValues() {
        String text=ModelSourceSanitizer.sanitizeRepository(StaticJavaParser.parse("""
            class Config {
              @Value("${allowed.roots:}") String roots;
              @Value("${password:private-fixture}") String password;
              @Value("${required}") String required;
            }
            """));
        assertTrue(text.contains("${allowed.roots:}"));assertTrue(text.contains("${password:[redacted]}"));
        assertTrue(text.contains("${required}"));assertFalse(text.contains("private-fixture"));
    }
    @Test void keepsStateTransitionsAndNumericDefaultsWithoutPreservingOtherArguments() {
        var unit=StaticJavaParser.parse("""
            class TaskService {
              String secret="PRIVATE_SECRET";
              @GetMapping("/tasks") void query(@RequestParam(defaultValue="5") int depth,
                  @RequestHeader(defaultValue="PRIVATE_DEFAULT") String token) {
                task.setStatus("FAILED"); builder.status("PENDING");
                updateTaskStatus(taskId,"COMPLETED","PRIVATE_ERROR");
                String stepStatus=degraded ? "DEGRADED" : "COMPLETED";
                if("RUNNING".equals(task.getStatus()) || status.equals("SKIPPED")) finish();
                password.equals("PRIVATE_PASSWORD"); logger.info("PRIVATE_LOG");
              }
            }
            """);
        String text=ModelSourceSanitizer.sanitizeRepository(unit);
        for(String value:new String[]{"FAILED","PENDING","COMPLETED","DEGRADED","RUNNING","SKIPPED","defaultValue = \"5\""})assertTrue(text.contains(value),value);
        for(String value:new String[]{"PRIVATE_SECRET","PRIVATE_DEFAULT","PRIVATE_ERROR","PRIVATE_PASSWORD","PRIVATE_LOG"})assertFalse(text.contains(value),value);
    }
    @Test void stripsCommentsAndConfigurationSecretsWhileKeepingHttpFieldNamesAndControlFlow() {
        var unit=StaticJavaParser.parse("""
            class Filter {
              // deployment-password-fixture
              @Value("${key:fixture-default-secret}") String key;
              @PostMapping("/login") String check(@RequestHeader("flToken") String token) {
                if (request.getHeader("requestId") == null) throw new Error("fixture-private-message");
                return "fixture-token-value";
              }
            }
            """);
        String result=ModelSourceSanitizer.sanitize(unit);
        for(String secret: new String[]{"deployment-password-fixture","fixture-default-secret","fixture-private-message","fixture-token-value"}) assertFalse(result.contains(secret));
        assertTrue(result.contains("flToken")); assertTrue(result.contains("requestId")); assertTrue(result.contains("/login")); assertTrue(result.contains("if ("));
    }
}
