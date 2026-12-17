package dev.studyforge;

import static org.assertj.core.api.Assertions.*;

import dev.studyforge.document.SourceParser;
import dev.studyforge.knowledge.Knowledge;
import dev.studyforge.retrieval.Retrieval;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class KnowledgeTest {
    @Test
    void paraphrasesShareSourcesAndRetainOffsets() throws Exception {
        var parser = new SourceParser(600000);
        var sources = new ArrayList<Knowledge.Source>();
        for (var name : List.of("01-manual.md", "02-notes.txt")) {
            var chunks =
                    parser.parse(
                            name.substring(name.lastIndexOf('.') + 1),
                            Files.readAllBytes(Path.of("../evaluation/fixtures", name)));
            var items = Knowledge.extract(chunks);
            for (var chunk : chunks)
                for (var c : items.get(chunk.seq())) {
                    assertThat(chunk.text().substring(c.start(), c.end())).isEqualTo(c.quote());
                    sources.add(
                            new Knowledge.Source(sources.size() + 1, chunk.seq(), name, "", "", c));
                }
        }
        var merged = Knowledge.merge(sources, "v2");
        assertThat(merged).hasSize(4);
        assertThat(merged.getFirst().sources()).hasSize(2);
        assertThat(merged.getFirst().relation()).isEqualTo("EQUIVALENT");
        assertThat(merged.getLast().relation()).isEqualTo("SUPPLEMENT");
        assertThat(merged).allMatch(c -> c.review().equals("ACCEPTED"));
    }

    @Test
    void definitionIsShortButDeduplicationRetainsConditions() throws Exception {
        var text = "访问规则是指管理员可以导出。访问规则是指成员可以导出。过期时间是指默认保留 60 秒。";
        var chunks =
                new SourceParser(600000)
                        .parse("txt", text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var items = Knowledge.extract(chunks).values().stream().flatMap(List::stream).toList();
        assertThat(items)
                .extracting(Knowledge.Candidate::concept)
                .containsExactly("访问规则", "访问规则", "过期时间");
        assertThat(items.getFirst().canonical()).isNotEqualTo(items.get(1).canonical());
    }

    @Test
    void reciprocalRankCountsEachRouteOnce() {
        var scores = Retrieval.fuse(List.of(1L, 2L, 2L), List.of(2L, 3L));
        assertThat(scores.get(2L)).isEqualTo(1d / 62 + 1d / 61);
        assertThat(scores.get(1L)).isEqualTo(1d / 61);
        assertThat(scores.get(3L)).isEqualTo(1d / 62);
    }
}
