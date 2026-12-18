package dev.studyforge.knowledge;

import static org.assertj.core.api.Assertions.*;

import dev.studyforge.document.SourceParser.Chunk;
import dev.studyforge.knowledge.Knowledge.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class MergeCorpusTest {
    static Source source(int i, String text) {
        var item = Knowledge.extract(List.of(new Chunk(i, "", 1, 1, text))).get(i).getFirst();
        assertThat(text.substring(item.start(), item.end())).isEqualTo(item.quote());
        return new Source(i, i, "file" + i, "page1", "hash" + i, item);
    }

    @Test
    void preserveScopeAndModality() {
        for (String pair :
                List.of("学生无权打印。 教师有权打印。", "报告应在提交后生成。 提交后必须生成报告。", "订单暂不支持退款。 订单不支持退款。")) {
            var row = pair.split(" ");
            assertThat(Knowledge.merge(List.of(source(1, row[0]), source(2, row[1])), ""))
                    .as(pair)
                    .hasSize(2)
                    .extracting(Merged::review)
                    .containsOnly("ACCEPTED");
        }
    }

    @Test
    void commonFacts() {
        for (String pair :
                List.of("用户可以导出报表。 用户不能导出报表。", "订单支持退款。 订单暂不支持退款。", "只有管理员可以删除记录。 所有用户都可以删除记录。")) {
            var row = pair.split(" ");
            assertThat(Knowledge.merge(List.of(source(1, row[0]), source(2, row[1])), ""))
                    .as(pair)
                    .extracting(Merged::review)
                    .containsExactly("DISPUTED", "DISPUTED");
        }
        for (String pair : List.of("请求超时时间为两分钟。 请求超时时间为一百二十秒。", "请求超时时间为30秒。 请求超时时间为半分钟。")) {
            var row = pair.split(" ");
            assertThat(Knowledge.merge(List.of(source(1, row[0]), source(2, row[1])), ""))
                    .as(pair)
                    .hasSize(1);
        }
    }

    @Test
    void originalAndExtendedCorpus() throws Exception {
        for (String cohort : List.of("retrieval", "merge", "quality", "unseen")) {
            int tp = 0, fp = 0, fn = 0, conflicts = 0, found = 0;
            var errors = new ArrayList<String>();
            for (var row :
                    Files.readAllLines(
                            cohort.equals("unseen")
                                    ? Path.of("../evaluation/quality/unseen.tsv")
                                    : Path.of("../evaluation", cohort, "pairs.tsv"))) {
                var cols = row.split("\t");
                var groups = Knowledge.merge(List.of(source(1, cols[1]), source(2, cols[2])), "");
                boolean expect = cols[0].equals("EQUIVALENT");
                boolean conflict = cols[0].equals("CONFLICT");
                if (expect && groups.size() == 1) tp++;
                if (!expect && groups.size() == 1) fp++;
                if (expect && groups.size() != 1) fn++;
                boolean disputed =
                        groups.size() == 2
                                && groups.stream().allMatch(g -> g.review().equals("DISPUTED"));
                if (conflict) conflicts++;
                if (disputed && conflict) found++;
                if (cohort.equals("unseen")) {
                    if (expect != (groups.size() == 1) || conflict != disputed)
                        System.out.println("HOLDOUT mismatch " + row);
                    if (disputed && !conflict) errors.add(row);
                    continue;
                }
                if (conflict != disputed
                        || !expect && groups.size() == 1
                        || cohort.equals("merge") && expect && groups.size() != 1) errors.add(row);
            }
            System.out.printf(
                    "CORPUS %s tp=%d fp=%d fn=%d conflict=%d/%d%n",
                    cohort, tp, fp, fn, found, conflicts);
            assertThat(errors).isEmpty();
            assertThat(fp).isZero();
            if (cohort.equals("unseen")) continue;
            if (cohort.equals("quality")) {
                assertThat(tp).isEqualTo(5);
                assertThat(found).isEqualTo(4);
            } else assertThat(tp).isGreaterThanOrEqualTo(cohort.equals("retrieval") ? 4 : 6);
        }
    }
}
