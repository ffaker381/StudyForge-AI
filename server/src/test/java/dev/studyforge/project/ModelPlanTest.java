package dev.studyforge.project;

import static dev.studyforge.project.PlanService.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import dev.studyforge.generation.AgentClient;
import dev.studyforge.knowledge.KnowledgeStore;
import dev.studyforge.task.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class ModelPlanTest {
    private final List<Long> catalog = List.of(314L, 102L, 511L, 807L);
    private final Project.Options opts = new Project.Options(true, true, 501, 4);

    @Test
    void preservesLocalMappingAndAllocatesExactTotalsForUnevenGroups() {
        var groups =
                new Proposal(
                        List.of(
                                new Group("A", "", List.of(3, 1, 4)),
                                new Group("B", "", List.of(2))));
        var result = allocate(groups, catalog, opts);
        assertThat(result.chapters().getFirst().conceptIds()).containsExactly(511L, 314L, 807L);
        assertThat(result.chapters()).extracting(c -> c.words()).containsExactly(251, 250);
        assertThat(result.chapters()).extracting(c -> c.questions()).containsExactly(3, 1);
        var quiz = allocate(groups, catalog, new Project.Options(false, true, 0, 4));
        assertThat(quiz.chapters()).extracting(c -> c.questions()).containsExactly(3, 1);
    }

    @Test
    void plannerMayNotDropRepeatOrInventConcepts() {
        for (var refs : List.of(List.of(1, 2, 3), List.of(1, 2, 3, 3), List.of(1, 2, 3, 511))) {
            var proposal = new Proposal(List.of(new Group("A", "", refs)));
            assertThatThrownBy(() -> allocate(proposal, catalog, opts)).hasMessageContaining("知识点");
        }
    }

    @Test
    void malformedGroupingGetsOneCorrectionAndIsNeverBlamedOnUpload() {
        var agent = mock(AgentClient.class);
        var knowledge = mock(KnowledgeStore.class);
        var task = new Tasks.Claim(1, 0, 2, 3, Phase.PLAN, "ROOT", "token", 0, null, 0);
        var project = new Project();
        project.setGoal("复习");
        project.setOptions(opts);
        when(knowledge.claims(3))
                .thenReturn(
                        catalog.stream()
                                .map(
                                        id ->
                                                new KnowledgeStore.Claim(
                                                        id,
                                                        id,
                                                        "name" + id,
                                                        "",
                                                        "statement",
                                                        "",
                                                        "ACCEPTED",
                                                        null,
                                                        List.of()))
                                .toList());
        when(agent.remote()).thenReturn(true);
        var invalid = new Proposal(List.of(new Group("A", "", List.of(1, 2, 2, 4))));
        var fixed = new Proposal(List.of(new Group("A", "", List.of(1, 2, 3, 4))));
        when(agent.run(eq(task), eq("PLANNER"), anyString(), any(), eq(Proposal.class), any()))
                .thenReturn(invalid, fixed, invalid, invalid);
        var service = new PlanService(null, null, agent, null, knowledge);
        assertThat(service.suggest(task, project).chapters().getFirst().conceptIds())
                .isEqualTo(catalog);
        assertThatThrownBy(() -> service.suggest(task, project))
                .isInstanceOfSatisfying(
                        AgentClient.ModelFailure.class,
                        e -> {
                            assertThat(e.code).isEqualTo("INVALID_PLAN");
                            assertThat(e.permanent).isTrue();
                        });
        verify(agent, times(4))
                .run(eq(task), eq("PLANNER"), anyString(), any(), eq(Proposal.class), any());
        verify(agent, times(2))
                .run(
                        eq(task),
                        eq("PLANNER"),
                        contains("重复或未知知识点"),
                        any(),
                        eq(Proposal.class),
                        any());
    }
}
