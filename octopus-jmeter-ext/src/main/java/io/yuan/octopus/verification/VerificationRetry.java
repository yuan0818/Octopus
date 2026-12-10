package io.yuan.octopus.verification;

import com.google.gson.*;
import java.util.Set;
import static io.yuan.octopus.verification.VerificationRules.require;

/** Opt-in observation of asynchronous storage changes. Absence always means one read round. */
public record VerificationRetry(int maxAttempts, int intervalMillis, String reason) {
    public void validate(int timeoutMillis) {
        require(maxAttempts >= 2 && maxAttempts <= 100, "重试总轮数为 2–100（含首次读取）");
        require(intervalMillis >= 100 && intervalMillis <= 5000 && intervalMillis < timeoutMillis,
                "重试间隔为 100–5000 毫秒，且小于总等待时间");
        require(reason != null && !reason.isBlank() && reason.length() <= 500, "请说明需要等待的异步数据同步行为");
    }

    static void validateJson(JsonElement value) {
        if (value == null || value.isJsonNull()) return;
        require(value.isJsonObject(), "retry 必须是对象或 null");
        var object=value.getAsJsonObject();
        require(object.keySet().equals(Set.of("maxAttempts", "intervalMillis", "reason")), "retry 需要总轮数、间隔和异步原因");
        for (String key : Set.of("maxAttempts", "intervalMillis")) {
            var number=object.get(key);
            require(number.isJsonPrimitive() && number.getAsJsonPrimitive().isNumber(), key+" 必须是整数");
            var decimal=number.getAsBigDecimal();
            require(decimal.stripTrailingZeros().scale()<=0 && decimal.signum()>0 && decimal.compareTo(java.math.BigDecimal.valueOf(5000))<=0, key+" 超出整数范围");
        }
        require(object.get("reason").isJsonPrimitive() && object.getAsJsonPrimitive("reason").isString(), "异步原因必须是文本");
    }

    static boolean awaitNext(VerificationRetry retry, int attempts, long deadline) throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Verification interrupted");
        if (retry == null || attempts >= retry.maxAttempts()) return false;
        // Never start a new round after the deadline, including when the last read used up the budget.
        if (deadline-System.nanoTime() <= retry.intervalMillis()*1_000_000L) return false;
        Thread.sleep(retry.intervalMillis());
        return System.nanoTime()<deadline;
    }
}
