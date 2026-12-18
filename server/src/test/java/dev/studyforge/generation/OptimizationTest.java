package dev.studyforge.generation;

import static dev.studyforge.generation.Critic.Verdict.*;
import static org.assertj.core.api.Assertions.*;

import dev.studyforge.generation.RepairMatcher.Gap;
import dev.studyforge.generation.StudyPack.Point;
import dev.studyforge.knowledge.KnowledgeStore.Evidence;
import java.util.*;
import org.junit.jupiter.api.Test;

class OptimizationTest {
    @Test
    void inventedQuantity() {
        assertThat(EvidenceRules.check("操作超时后会自动重试。", "操作超时后会自动重试10次。"))
                .isEqualTo(INSUFFICIENT_EVIDENCE);
        assertThat(EvidenceRules.check("只有管理员可以删除记录。", "所有用户都可以删除记录。")).isEqualTo(CONTRADICTION);
        assertThat(EvidenceRules.check("获取锁后才能执行写操作。", "能执行写操作。")).isEqualTo(INSUFFICIENT_EVIDENCE);
        assertThat(EvidenceRules.check("请求等待半分钟。", "请求等待一百秒。")).isEqualTo(CONTRADICTION);
    }

    @Test
    void maximumMatchesExhaustiveSearch() {
        var options = List.of(point(1, "A"), point(2, "B"), point(3, "C"));
        for (int code = 0; code < 256; code++) {
            var gaps = new ArrayList<Gap>();
            for (int n = 0; n < 4; n++)
                gaps.add(new Gap("Q" + n, "E" + (1 + ((code >> (2 * n)) & 3))));
            var assignments = RepairMatcher.match(gaps, options, Set.of(1L));
            assertThat(assignments).hasSize(best(gaps, options));
            assertThat(assignments.values()).doesNotHaveDuplicates().isSubsetOf(options);
            for (var gap : gaps) {
                var match = assignments.get(gap.slot());
                if (match != null) assertThat(match.id()).isNotEqualTo(gap.previous());
            }
        }
    }

    int best(List<Gap> gaps, List<Point> options) {
        if (gaps.isEmpty()) return 0;
        var rest = gaps.subList(1, gaps.size());
        int count = best(rest, options);
        for (var option : options)
            if (!option.id().equals(gaps.getFirst().previous())) {
                var left = new ArrayList<>(options);
                left.remove(option);
                count = Math.max(count, 1 + best(rest, left));
            }
        return count;
    }

    @Test
    void matching() {
        var gaps = List.of(new Gap("A", null), new Gap("B", "E2"));
        var options = List.of(point(1, "A"), point(2, "B"));
        for (var order : List.of(gaps, gaps.reversed())) {
            assertThat(RepairMatcher.match(order, options, Set.of()))
                    .containsExactlyInAnyOrderEntriesOf(
                            Map.of("A", options.getLast(), "B", options.getFirst()));
        }
    }

    @Test
    void prefersUncoveredAndNeverReusesFailedEvidence() {
        var options = List.of(point(1, "A"), point(2, "B"));
        var gap = new Gap("A", null);
        assertThat(RepairMatcher.match(List.of(gap), options, Set.of(1L)))
                .containsEntry("A", options.getLast());
        assertThat(
                        RepairMatcher.match(
                                List.of(new Gap("B", "E1")), List.of(options.getFirst()), Set.of()))
                .isEmpty();
    }

    @Test
    void handlesMoreThanTwelveCandidatesAndEightGaps() {
        var gaps = new ArrayList<Gap>();
        var sources = new ArrayList<Point>();
        for (int i = 1; i <= 16; i++) {
            gaps.add(new Gap("Q" + i, "E" + i));
            sources.add(point(i, "A"));
        }
        var result = RepairMatcher.match(gaps, sources, Set.of());
        assertThat(result.values()).containsExactlyInAnyOrderElementsOf(sources);
        for (var gap : gaps) assertThat(result.get(gap.slot()).id()).isNotEqualTo(gap.previous());
    }

    static Point point(long n, String file) {
        String text = "abcdefghij";
        return new Point(
                "E" + n, 1, "", text, n, List.of(new Evidence(n, 1, file, "", "", 0, 10, text)));
    }

    @Test
    void relevance() {
        var chapter = new Plan.Chapter("", "", List.of(1L, 2L, 3L), 20, 2);
        var points = List.of(point(1, "A"), point(2, "A"), point(3, "B"));
        var ordered =
                EvidenceSelector.order(
                        chapter, points, new EvidenceSelector.Rank(List.of(1L, 2L), false));
        assertThat(EvidenceSelector.book(ordered, 20))
                .extracting(Point::id)
                .containsExactly("E1", "E2");
        assertThat(
                        EvidenceSelector.order(
                                chapter,
                                points,
                                new EvidenceSelector.Rank(List.of(1L, 2L, 3L), false)))
                .extracting(Point::id)
                .containsExactly("E1", "E3", "E2");
    }
}
