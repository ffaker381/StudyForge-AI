package dev.studyforge.generation;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.ops.ForgeMetrics;
import dev.studyforge.retrieval.Retrieval;
import dev.studyforge.task.Tasks;
import java.util.*;
import org.junit.jupiter.api.Test;

class EvidenceSelectorTest {
    @Test
    void oldReportStillReadable() throws Exception {
        var old =
                new ObjectMapper()
                        .readValue(
                                "{\"version\":1,\"markdown\":\"旧版\"}", QualityReview.Summary.class);
        assertThat(old.markdown()).isEqualTo("旧版");
    }

    @Test
    void oneQueryPreservesHybridRankingAndDegradedFlag() {
        var chapter = new Plan.Chapter("事务", "隔离", List.of(1L), 1, 0);
        String goal = "复习队列、缓存、事务";
        var retrieval = mock(Retrieval.class);
        var metrics = mock(ForgeMetrics.class);
        var first = new Retrieval.Hit(1, "", "", "", false, 0);
        var second = new Retrieval.Hit(2, "", "", "", false, 0);
        when(retrieval.search(anyLong(), anyLong(), anyString(), isNull()))
                .thenReturn(new Retrieval.Result(true, List.of(second, first, second)));
        var selector = new EvidenceSelector(retrieval, metrics, null, null, null);
        var rank = selector.lookup(mock(Tasks.Claim.class), chapter, goal);
        assertThat(rank).isEqualTo(new EvidenceSelector.Rank(List.of(2L, 1L), true));
        verify(retrieval).search(0L, 0L, "事务 隔离 " + goal, null);
        verifyNoMoreInteractions(retrieval);
    }

    @Test
    void unavailableSearchRetainsChapterFallbackButDoesNotSwallowInterrupt() {
        var retrieval = mock(Retrieval.class);
        var selector = new EvidenceSelector(retrieval, mock(ForgeMetrics.class), null, null, null);
        var task = mock(Tasks.Claim.class);
        var chapter = new Plan.Chapter("标题", "重点", List.of(1L), 1, 0);
        when(retrieval.search(anyLong(), anyLong(), anyString(), isNull()))
                .thenThrow(new org.springframework.web.client.ResourceAccessException("offline"));
        assertThat(selector.lookup(task, chapter, ""))
                .isEqualTo(new EvidenceSelector.Rank(List.of(), true));
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> selector.lookup(task, chapter, ""))
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            Thread.interrupted();
        }
        verify(retrieval, times(1)).search(anyLong(), anyLong(), anyString(), isNull());
    }
}
