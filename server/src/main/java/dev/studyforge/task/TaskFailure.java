package dev.studyforge.task;

import dev.studyforge.FailurePolicy;
import dev.studyforge.generation.AgentClient.ModelFailure;
import dev.studyforge.generation.CallBudget;

record TaskFailure(String code, String message, boolean permanent) {
    static TaskFailure from(RuntimeException ex) {
        if (ex instanceof CallBudget.Exhausted)
            return new TaskFailure("BUDGET_EXCEEDED", "项目调用次数或 Token 预算不足，已停止生成", true);
        if (ex instanceof ModelFailure model)
            return new TaskFailure("MODEL_" + model.code, model.getMessage(), model.permanent);
        var policy = FailurePolicy.classify(ex);
        String code =
                switch (policy.code()) {
                    case "INTERNAL_ERROR" -> "EXECUTION_ERROR";
                    case "CONFLICT" -> "DATA_CONFLICT";
                    default ->
                            policy.retryable() && !policy.code().equals("DATABASE_UNAVAILABLE")
                                    ? "DEPENDENCY_UNAVAILABLE"
                                    : policy.code();
                };
        return new TaskFailure(code, policy.message(), !policy.retryable());
    }
}
