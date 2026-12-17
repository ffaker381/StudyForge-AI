package dev.studyforge.knowledge;

import static dev.studyforge.knowledge.MergeCorpusTest.source;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import dev.studyforge.generation.*;
import dev.studyforge.knowledge.SemanticMerge.*;
import dev.studyforge.retrieval.VectorStore;
import dev.studyforge.task.Tasks;
import java.util.*;
import org.junit.jupiter.api.Test;

class SemanticMergeTest {
    final VectorStore vectors = mock(VectorStore.class);
    final AgentClient model = mock(AgentClient.class);
    final CallBudget budget = mock(CallBudget.class);
    final Tasks.Claim task = mock(Tasks.Claim.class);
    final SemanticMerge merge = new SemanticMerge(vectors, model, budget, true);
    final List<Knowledge.Source> inputs =
            List.of(source(1, "连接池用于复用连接。"), source(2, "连接池用于重复使用连接。"));

    @Test
    void mergeKeepsQuotesAndStopsOnFailureOrLowBudget() {
        when(model.remote()).thenReturn(true);
        when(vectors.questionVector(anyString())).thenReturn(new float[] {1, 0});
        when(budget.read(0)).thenReturn(new CallBudget.Usage(0, 0, 60, 50000, List.of()));
        when(model.run(eq(task), eq("MERGE"), anyString(), any(), eq(Response.class), any()))
                .thenReturn(new Response(List.of(new Vote(1, Relation.EQUIVALENT))))
                .thenThrow(new AgentClient.ModelFailure("TIMEOUT", false, "timeout"));
        var result = merge.merge(task, inputs, "");
        assertThat(result).hasSize(1);
        assertThat(result.getFirst().sources()).isEqualTo(inputs);
        assertThat(merge.merge(task, inputs, "")).hasSize(2);
        when(budget.read(0)).thenReturn(new CallBudget.Usage(58, 0, 60, 50000, List.of()));
        assertThat(merge.merge(task, inputs, "")).hasSize(2);
        verify(model, times(2))
                .run(eq(task), eq("MERGE"), anyString(), any(), eq(Response.class), any());
    }

    @Test
    void noTransitiveMergesAndMalformedVotesAreIgnored() {
        var base =
                Knowledge.merge(
                        List.of(inputs.getFirst(), inputs.getLast(), source(3, "连接池用于高效复用连接。")),
                        "");
        var pairs = List.of(new Match(0, 1, .99), new Match(1, 2, .97));
        var vote = new Vote(1, Relation.EQUIVALENT);
        assertThat(SemanticMerge.apply(base, pairs, new Response(List.of(vote, vote))))
                .isEqualTo(base);
        assertThat(
                        SemanticMerge.apply(
                                base,
                                pairs,
                                new Response(List.of(vote, new Vote(4, Relation.CONFLICT)))))
                .isEqualTo(base);
        assertThat(
                        SemanticMerge.apply(
                                base,
                                pairs,
                                new Response(List.of(vote, new Vote(2, Relation.EQUIVALENT)))))
                .hasSize(2);
        var disputed =
                SemanticMerge.apply(
                        base, pairs, new Response(List.of(vote, new Vote(2, Relation.CONFLICT))));
        assertThat(disputed)
                .extracting(Knowledge.Merged::review)
                .containsExactly("ACCEPTED", "DISPUTED", "DISPUTED");
    }

    @Test
    void boundedCandidatesNeverMixVersionNumbersSubjectsOrPolarity() {
        var blocked =
                Knowledge.merge(
                        List.of(
                                inputs.getFirst(),
                                source(2, "连接池用于复用10个连接。"),
                                source(3, "缓存池用于重复使用连接。"),
                                source(4, "连接池用于避免不必要的连接。"),
                                source(5, "连接池用于复用连接v2。")),
                        "");
        assertThat(merge.shortlist(blocked)).isEmpty();
        verifyNoInteractions(vectors);
        when(vectors.questionVector(anyString())).thenReturn(new float[] {1, 0});
        var many =
                java.util.stream.IntStream.range(0, 130)
                        .mapToObj(i -> source(i, "连接池用于复用连接" + (char) ('一' + 200 + i) + "资源。"))
                        .toList();
        assertThat(merge.shortlist(Knowledge.merge(many, ""))).hasSize(8);
        verify(vectors, atMost(SemanticMerge.LIMIT)).questionVector(anyString());
    }
}
