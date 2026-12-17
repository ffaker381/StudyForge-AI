package dev.studyforge.generation;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.generation.StudyPack.*;
import dev.studyforge.ops.ForgeMetrics;
import dev.studyforge.retrieval.Retrieval;
import dev.studyforge.task.Tasks;
import java.util.*;
import org.junit.jupiter.api.Test;

class GoalReviewTest {
    @Test
    void groundedTermsOnly() throws Exception {
        var source = new Point("E2", 1, "", "缓存、队列与日志");
        var q =
                new Question(
                        "Q1", "SINGLE", "选择匹配项", List.of("缓存", "队列", "持久化", "事务"), 0, "解释", "E2");
        var part =
                new AgentExecutor.Part(
                        List.of(source),
                        List.of(new Paragraph("日志", "E2"), new Paragraph("事务", "E2")),
                        List.of(q),
                        false);
        var checks = GoalReview.check("掌握缓存、队列、日志、事务、缓存", List.of(part));
        assertThat(checks)
                .extracting(GoalReview.Check::evidenceId)
                .containsExactly("E2", null, "E2", null);
        assertThat(GoalReview.terms("目标甲、目标乙、目标丙、目标丁、目标戊、目标己、目标庚、目标辛、目标壬")).hasSize(8);
        var old =
                new ObjectMapper()
                        .readValue(
                                "{\"version\":1,\"markdown\":\"旧版\"}", QualityReview.Summary.class);
        assertThat(old.markdown()).isEqualTo("旧版");
    }

    @Test
    void partialFailureKeepsOtherRanksAndHonorsMaximumQueryCount() {
        var chapter = new Plan.Chapter("事务", "隔离", List.of(1L), 1, 0);
        String goal = "复习队列、缓存、事务";
        var queries = GoalReview.queries(chapter, goal);
        assertThat(queries).containsExactly("事务 隔离 " + goal, "事务", "队列");
        var task = mock(Tasks.Claim.class);
        when(task.project()).thenReturn(9L);
        when(task.owner()).thenReturn(4L);
        var retrieval = mock(Retrieval.class);
        var metrics = mock(ForgeMetrics.class);
        var first = new Retrieval.Hit(1, "", "", "", false, 0);
        var second = new Retrieval.Hit(2, "", "", "", false, 0);
        when(retrieval.search(4, 9, queries.getFirst(), null))
                .thenReturn(new Retrieval.Result(false, List.of(first, second)));
        when(retrieval.search(4, 9, "事务", null))
                .thenThrow(new org.springframework.web.client.ResourceAccessException("offline"));
        when(retrieval.search(4, 9, "队列", null))
                .thenReturn(new Retrieval.Result(false, List.of(second)));
        var rank =
                new EvidenceSelector(retrieval, metrics, null, null, null)
                        .lookup(task, chapter, goal);
        assertThat(rank).isEqualTo(new EvidenceSelector.Rank(List.of(2L, 1L), true));
        verify(metrics).decision(ForgeMetrics.Decision.RETRIEVAL_DEGRADED);
        verify(retrieval, times(3)).search(eq(4L), eq(9L), anyString(), isNull());
    }
}
