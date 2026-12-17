package dev.studyforge.infrastructure;

import java.util.concurrent.TimeoutException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Deterministic fixtures supplied by the caller, never inferred from input text. */
@Component
@ConditionalOnProperty(name = "studyforge.model.mode", havingValue = "stub")
public class StubModel {
    public enum Scenario {
        OK,
        TIMEOUT,
        MISSING_FIELD,
        INVALID_CITATION,
        CONFLICT
    }

    public String generate(Scenario scenario) throws TimeoutException {
        return switch (scenario) {
            case OK ->
                    """
                    {"statement":"v2 默认最多重试 3 次，不含首次投递。","evidenceIds":["E1"]}
                    """;
            case TIMEOUT -> throw new TimeoutException("模拟模型超时");
            case MISSING_FIELD ->
                    """
                    {"statement":"缺少证据字段"}
                    """;
            case INVALID_CITATION ->
                    """
                    {"statement":"v2 默认最多重试 3 次。","evidenceIds":["E999"]}
                    """;
            case CONFLICT ->
                    """
                    {"statement":"v2 默认最多重试 5 次，不含首次投递。","evidenceIds":["E1"]}
                    """;
        };
    }
}
