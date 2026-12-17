package dev.studyforge.generation;

import static dev.studyforge.generation.Critic.Verdict.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

class EvidenceRulesTest {
    @ParameterizedTest(name = "{0} {index}: {3}")
    @CsvFileSource(resources = "/m11-evidence.tsv", delimiter = '\t', numLinesToSkip = 1)
    void rulePair(String category, Critic.Verdict expected, String source, String claim) {
        assertThat(EvidenceRules.check(source, claim)).as(category).isEqualTo(expected);
    }

    @Test
    void aWrongClaimCannotPassEvenIfModelAgreesButFalseBooleanQuestionsRemainValid() {
        var client = mock(AgentClient.class);
        var critic = new Critic(client);
        when(client.remote()).thenReturn(true);
        doReturn(new Critic.Decision("SUPPORTED", List.of(), false))
                .when(client)
                .run(isNull(), eq("CRITIC"), anyString(), any(), eq(Critic.Decision.class), any());
        var source = new StudyPack.Point("E1", 1, "说明", "等待 5 秒后重试。", 1L, List.of());
        String wrong = "等待 5 分钟后重试。";
        assertThat(critic.paragraph(null, new StudyPack.Paragraph(wrong, "E1"), source))
                .isEqualTo(CONTRADICTION);
        var q = new StudyPack.Question("Q1", "SHORT", "需要等待多长时间？", List.of(), -1, wrong, "E1");
        assertThat(critic.grade(null, q, source)).isEqualTo(CONTRADICTION);
        var bool =
                new StudyPack.Question(
                        "Q2", "BOOLEAN", wrong, List.of("一致", "不一致"), 1, "时间单位有误", "E1");
        assertThat(critic.grade(null, bool, source)).isEqualTo(PASS);
    }
}
