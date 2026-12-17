package dev.studyforge;

import static dev.studyforge.infrastructure.StubModel.Scenario.*;
import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.infrastructure.StubModel;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

class StubModelTest {
    @Test
    void reproducibleExamples() throws Exception {
        var stub = new StubModel();
        assertThat(stub.generate(OK)).contains("3 次", "E1");
        assertThat(stub.generate(CONFLICT)).contains("5 次", "E1");
        assertThat(stub.generate(INVALID_CITATION)).contains("E999");
        assertThat(new ObjectMapper().readTree(stub.generate(MISSING_FIELD)).has("evidenceIds"))
                .isFalse();
        assertThatThrownBy(() -> stub.generate(TIMEOUT)).isInstanceOf(TimeoutException.class);
    }
}
