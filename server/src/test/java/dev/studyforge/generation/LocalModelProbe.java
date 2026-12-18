package dev.studyforge.generation;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.embedding.onnx.bgesmallzhv15q.BgeSmallZhV15QuantizedEmbeddingModel;
import dev.studyforge.document.SourceParser.Chunk;
import dev.studyforge.knowledge.Knowledge;
import dev.studyforge.knowledge.SemanticMerge;
import dev.studyforge.ops.ForgeMetrics;
import dev.studyforge.retrieval.VectorStore;
import dev.studyforge.task.Tasks;
import java.util.*;
import org.junit.jupiter.api.Test;

/**
 * Opt-in only: node evaluation/agent/loopback.mjs runs the real local models against fixed
 * examples.
 */
class LocalModelProbe {
    @Test
    void semanticDecisionPreservesBothSources() {
        var budget = mock(CallBudget.class);
        var task = mock(Tasks.Claim.class);
        when(task.target()).thenReturn("PROBE");
        when(budget.read(0)).thenReturn(new CallBudget.Usage(0, 0, 60, 100000, List.of()));
        var client =
                new AgentClient(
                        new ObjectMapper(),
                        budget,
                        mock(ForgeMetrics.class),
                        "openai",
                        "Qwen3-4B-Instruct-2507-Q4_K_M",
                        System.getenv("SF_PROBE_KEY"),
                        "http://127.0.0.1:19107/v1",
                        90);
        var embed = new BgeSmallZhV15QuantizedEmbeddingModel();
        var vectors = mock(VectorStore.class);
        when(vectors.questionVector(anyString()))
                .thenAnswer(i -> embed.embed((String) i.getArgument(0)).content().vector());
        var merge = new SemanticMerge(vectors, client, budget, true);
        var sources = new ArrayList<Knowledge.Source>();
        for (var text : List.of("连接池用于复用数据库连接。", "连接池用于重复使用数据库连接。")) {
            int id = sources.size() + 1;
            var c = Knowledge.extract(List.of(new Chunk(id, "", 1, 1, text))).get(id).getFirst();
            sources.add(new Knowledge.Source(id, id, "doc" + id, "page", "hash" + id, c));
        }
        assertThat(Knowledge.merge(sources, "")).hasSize(2);
        var merged = merge.merge(task, sources, "");
        System.out.println("PROBE merged=" + merged.size());
        assertThat(merged).hasSize(1);
        assertThat(merged.getFirst().sources()).hasSize(2);
    }
}
