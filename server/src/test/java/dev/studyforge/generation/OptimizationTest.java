package dev.studyforge.generation;

import static dev.studyforge.generation.Critic.Verdict.*;
import static org.assertj.core.api.Assertions.*;

import dev.studyforge.generation.ChapterReplanner.*;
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
        var options =
                List.of(
                        new Option("a", 1, "", false),
                        new Option("b", 2, "", true),
                        new Option("c", 3, "", true));
        for (int code = 0; code < 256; code++) {
            var gaps = new ArrayList<Gap>();
            for (int n = 0; n < 4; n++)
                gaps.add(
                        new Gap(
                                "Q" + n,
                                DUPLICATE,
                                "abcd"
                                        .substring(
                                                (code >> (2 * n)) & 3,
                                                1 + ((code >> (2 * n)) & 3))));
            var r = new Request("", "", gaps, options);
            var assignments = ChapterReplanner.allocate(r);
            assertThat(assignments).hasSize(best(gaps, options));
            assertThat(ChapterReplanner.valid(r, assignments, new Proposal(assignments))).isTrue();
        }
    }

    int best(List<Gap> gaps, List<Option> options) {
        if (gaps.isEmpty()) return 0;
        var rest = gaps.subList(1, gaps.size());
        int count = best(rest, options);
        for (var option : options)
            if (!option.evidenceId().equals(gaps.getFirst().previous())) {
                var left = new ArrayList<>(options);
                left.remove(option);
                count = Math.max(count, 1 + best(rest, left));
            }
        return count;
    }

    @Test
    void matching() {
        var gaps =
                List.of(
                        new Gap("A", INVALID_CITATION, null),
                        new Gap("B", INSUFFICIENT_EVIDENCE, "E2"));
        var options = List.of(new Option("E1", 1, "", true), new Option("E2", 2, "", true));
        for (var order : List.of(gaps, gaps.reversed())) {
            var request = new Request("", "", order, options);
            var actual = ChapterReplanner.allocate(request);
            assertThat(actual)
                    .containsExactlyInAnyOrder(
                            new Assignment("A", "E2"), new Assignment("B", "E1"));
            assertThat(ChapterReplanner.valid(request, actual, new Proposal(actual))).isTrue();
        }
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
