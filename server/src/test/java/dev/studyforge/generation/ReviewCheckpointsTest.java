package dev.studyforge.generation;

import static dev.studyforge.generation.Critic.Verdict.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.generation.ChapterReplanner.*;
import dev.studyforge.knowledge.KnowledgeStore;
import dev.studyforge.knowledge.KnowledgeStore.Claim;
import dev.studyforge.knowledge.KnowledgeStore.Evidence;
import dev.studyforge.retrieval.Retrieval;
import dev.studyforge.task.Phase;
import dev.studyforge.task.Tasks;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.jdbc.JdbcTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

@JdbcTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ReviewCheckpointsTest {
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    private final AgentClient agent = mock(AgentClient.class);
    private final Plan plan =
            new Plan(1, List.of(new Plan.Chapter("线程池", "条件", List.of(1L), 0, 3)));
    private final AtomicInteger calls = new AtomicInteger();
    private Tasks.Claim claim;
    private ReviewCheckpoints store;

    @BeforeEach
    void setup() {
        String login = UUID.randomUUID().toString().replace("-", "");
        db.update("INSERT INTO app_user(login_name,password_hash) VALUES(?,'test')", login);
        long user =
                db.queryForObject("SELECT id FROM app_user WHERE login_name=?", Long.class, login);
        db.update(
                """
                INSERT INTO project(user_id,title,goal,options_json,status,stage,plan_version)
                VALUES(?,'t','g','{}','VALIDATING','VALIDATE',1)
                """,
                user);
        long project =
                db.queryForObject("SELECT id FROM project WHERE user_id=?", Long.class, user);
        var now = LocalDateTime.now(ZoneOffset.UTC);
        db.update(
                """
                INSERT INTO sub_task(project_id,plan_version,task_type,status,next_run_at,run_token,lease_until)
                VALUES(?,1,'VALIDATE','RUNNING',?,'active',?)
                """,
                project,
                now,
                now.plusMinutes(2));
        long task =
                db.queryForObject(
                        "SELECT id FROM sub_task WHERE project_id=?", Long.class, project);
        claim =
                new Tasks.Claim(
                        task, 1, user, project, Phase.VALIDATE, "ROOT", "active", 0, null, 0);
        when(agent.modelName()).thenReturn("model-a");
        when(agent.providerIdentity()).thenReturn("endpoint-a");
        store = new ReviewCheckpoints(db, tx, new ObjectMapper(), agent);
    }

    private Critic.Verdict grade(String source) {
        return store.open(claim, plan)
                .compute(
                        "QUIZ:1:1:2",
                        0,
                        "QUESTION",
                        List.of("question", source),
                        Critic.Verdict.class,
                        () -> {
                            calls.incrementAndGet();
                            return PASS;
                        });
    }

    @Test
    void reloadBindsSourceModelPromptAndPayloadIntegrity() {
        grade("source");
        grade("source");
        assertThat(calls).hasValue(1);
        grade("changed");
        assertThat(calls).hasValue(2);
        when(agent.modelName()).thenReturn("model-b");
        grade("changed");
        when(agent.providerIdentity()).thenReturn("endpoint-b");
        grade("changed");
        db.update(
                "UPDATE review_checkpoint SET prompt_version='old' WHERE project_id=?",
                claim.project());
        grade("changed");
        db.update(
                "UPDATE review_checkpoint SET result_json='{}' WHERE project_id=?",
                claim.project());
        grade("changed");
        assertThat(calls).hasValue(6);
        db.update(
                "UPDATE review_checkpoint SET created_at=? WHERE project_id=?",
                LocalDateTime.now(ZoneOffset.UTC).minusDays(2),
                claim.project());
        grade("changed");
        assertThat(calls).hasValue(7);
    }

    @Test
    void repairedQuestionSurvivesButAnotherRoundDoesNotReuseIt() {
        var question = new StudyPack.Question("Q1", "SHORT", "什么是队列？", List.of(), -1, "顺序存储", "E1");
        store.open(claim, plan)
                .compute(
                        "QUIZ:1:1:1",
                        1,
                        "REPAIR",
                        "input",
                        StudyPack.Question.class,
                        () -> question);
        var next = store.open(claim, plan);
        assertThat(
                        next.compute(
                                "QUIZ:1:1:1",
                                1,
                                "REPAIR",
                                "input",
                                StudyPack.Question.class,
                                () -> {
                                    throw new AssertionError("repeat");
                                }))
                .isEqualTo(question);
        assertThat(
                        next.compute(
                                "QUIZ:1:1:1",
                                2,
                                "REPAIR",
                                "input",
                                StudyPack.Question.class,
                                () -> null))
                .isNull();
    }

    @Test
    void budgetAndUnverifiedNeverBecomeApprovals() {
        for (var verdict : List.of(BUDGET, UNVERIFIED))
            store.open(claim, plan)
                    .compute(
                            "QUIZ:1:1:2",
                            0,
                            "QUESTION",
                            List.of("question", "source"),
                            Critic.Verdict.class,
                            () -> verdict);
        assertThat(grade("source")).isEqualTo(PASS);
        assertThat(calls).hasValue(1);
    }

    @Test
    void staleLeaseCannotSaveDecision() {
        db.update("UPDATE sub_task SET run_token='new-token' WHERE id=?", claim.id());
        assertThatThrownBy(() -> grade("original"))
                .isInstanceOf(ReviewCheckpoints.StaleReview.class);
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM review_checkpoint WHERE project_id=?",
                                Integer.class,
                                claim.project()))
                .isZero();
    }

    @Test
    void initialSelectionUsesRrfForBothArtifactsAndFreezesQuizOffsets() {
        db.update(
                "UPDATE project SET status='GENERATING',stage='GENERATE' WHERE id=?",
                claim.project());
        db.update("UPDATE sub_task SET task_type='GENERATE' WHERE id=?", claim.id());
        var retrieval = mock(Retrieval.class);
        var knowledge = mock(KnowledgeStore.class);
        var input = new ArrayList<Claim>();
        for (long i = 1; i <= 9; i++) {
            String text = "线程池中每个队列最多放入" + i + "个任务。";
            var e =
                    new Evidence(
                            i,
                            (int) i,
                            i == 6 ? "other" : "first",
                            "loc",
                            "hash",
                            0,
                            text.length(),
                            text);
            input.add(
                    new Claim(
                            i,
                            i,
                            "队列",
                            "",
                            "" + text,
                            "UNRELATED",
                            i == 7 ? "DISPUTED" : "ACCEPTED",
                            null,
                            List.of(e)));
        }
        when(knowledge.claims(claim.project())).thenReturn(input);
        when(retrieval.search(eq(claim.owner()), eq(claim.project()), eq("线程池 队列 复习"), isNull()))
                .thenReturn(
                        new Retrieval.Result(
                                true,
                                List.of(
                                        new Retrieval.Hit(7, "", "", "", false, 1),
                                        new Retrieval.Hit(9, "", "", "", false, .9),
                                        new Retrieval.Hit(6, "", "", "", false, .8))))
                .thenThrow(new AssertionError("repeated retrieval may change batch order"));
        when(agent.run(any(), anyString(), anyString(), any(), any(), any()))
                .thenAnswer(i -> i.getArgument(5, java.util.function.Supplier.class).get());
        var chapter = new Plan.Chapter("线程池", "队列", List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L), 1, 6);
        var outline = new Plan(1, List.of(chapter));
        var selector =
                new EvidenceSelector(
                        retrieval,
                        mock(dev.studyforge.ops.ForgeMetrics.class),
                        db,
                        tx,
                        new ObjectMapper());
        var exec = new AgentExecutor(agent, mock(CallBudget.class), selector, knowledge);
        var parts = new ArrayList<AgentExecutor.Part>();
        for (var job : outline.jobs()) {
            var task =
                    new Tasks.Claim(
                            claim.id(),
                            1,
                            claim.owner(),
                            claim.project(),
                            Phase.GENERATE,
                            job.key(),
                            "active",
                            0,
                            null,
                            0);
            parts.add(exec.execute(task, "复习", outline));
        }
        assertThat(parts).allMatch(AgentExecutor.Part::degraded);
        assertThat(parts.get(0).evidence())
                .extracting(StudyPack.Point::conceptId)
                .containsExactly(6L);
        assertThat(parts.get(1).evidence().getFirst().conceptId()).isEqualTo(6L);
        assertThat(
                        parts.subList(1, 3).stream()
                                .flatMap(p -> p.evidence().stream())
                                .map(StudyPack.Point::conceptId))
                .hasSize(6)
                .doesNotHaveDuplicates()
                .doesNotContain(7L, 9L);
        assertThat(EvidenceSelector.query(chapter, "复习".repeat(300))).hasSizeLessThanOrEqualTo(300);
        assertThat(
                        EvidenceSelector.book(
                                Collections.nCopies(300, parts.getFirst().evidence().getFirst()),
                                100000))
                .hasSize(200);
    }

    @Test
    void fallbackCannotSaveWithRevokedLease() {
        var retrieval = mock(Retrieval.class);
        when(retrieval.search(anyLong(), anyLong(), anyString(), isNull()))
                .thenThrow(new IllegalStateException("offline"));
        var selector =
                new EvidenceSelector(
                        retrieval,
                        mock(dev.studyforge.ops.ForgeMetrics.class),
                        db,
                        tx,
                        new ObjectMapper());
        assertThatThrownBy(() -> selector.select(claim, plan, 0, "goal"))
                .hasMessageContaining("Expired generation lease");
        assertThat(
                        db.queryForObject(
                                "SELECT evidence_rank_json FROM project WHERE id=?",
                                String.class,
                                claim.project()))
                .isNull();
    }

    @Test
    void localReplanValidatesScopeAndReusesExactlyOneDecision() {
        var budget = mock(CallBudget.class);
        when(budget.read(claim.project()))
                .thenReturn(new CallBudget.Usage(0, 0, 60, 100000, List.of()));
        when(agent.remote()).thenReturn(true);
        var planner = new ChapterReplanner(agent, budget);
        var gaps = List.of(new Gap("QUIZ:1:1:1", DUPLICATE, "E0"));
        var candidates =
                List.of(
                        new StudyPack.Point("E1", 1, "a", "第一条", 1L, List.of()),
                        new StudyPack.Point("E2", 2, "b", "第二条", 1L, List.of()),
                        new StudyPack.Point("E3", 3, "c", "跨章", 2L, List.of()));
        var valid = new Proposal(List.of(new Assignment("QUIZ:1:1:1", "E2")));
        var invalid = new Proposal(List.of(new Assignment("QUIZ:1:1:1", "E3")));
        when(agent.run(eq(claim), eq("REPLAN"), anyString(), any(), eq(Proposal.class), any()))
                .thenReturn(valid, invalid);
        var first =
                planner.plan(
                        claim,
                        store.open(claim, plan),
                        0,
                        1,
                        plan.chapters().getFirst(),
                        gaps,
                        candidates,
                        Set.of());
        assertThat(first.assignments()).isEqualTo(valid.assignments());
        var replay =
                planner.plan(
                        claim,
                        store.open(claim, plan),
                        0,
                        1,
                        plan.chapters().getFirst(),
                        gaps,
                        candidates,
                        Set.of());
        assertThat(replay).isEqualTo(first);
        verify(agent, times(1))
                .run(eq(claim), eq("REPLAN"), anyString(), any(), eq(Proposal.class), any());
        var second =
                planner.plan(
                        claim,
                        store.open(claim, plan),
                        0,
                        2,
                        plan.chapters().getFirst(),
                        gaps,
                        candidates,
                        Set.of());
        assertThat(second.mode()).isEqualTo("无效方案回退");
        assertThat(second.assignments().getFirst().evidenceId()).isEqualTo("E1");
    }

    @Test
    void rejectsDuplicateSlotsOrEvidenceAndProtectsBudget() {
        var budget = mock(CallBudget.class);
        var planner = new ChapterReplanner(agent, budget);
        var request =
                new Request(
                        "t",
                        "f",
                        List.of(new Gap("A", DUPLICATE, "E2"), new Gap("B", MISSING, null)),
                        List.of(new Option("E1", 1, "a", true), new Option("E2", 2, "b", true)));
        var expected = ChapterReplanner.allocate(request);
        var first = expected.getFirst();
        for (var response :
                List.of(
                        List.of(first, first),
                        List.of(first, new Assignment("B", "E1")),
                        List.of(first, new Assignment("C", "E2")),
                        List.of(new Assignment("A", "E2"), new Assignment("B", "E1")))) {
            assertThat(ChapterReplanner.valid(request, expected, new Proposal(response))).isFalse();
        }
        when(agent.remote()).thenReturn(true);
        when(budget.read(claim.project()))
                .thenReturn(
                        new CallBudget.Usage(59, 0, 60, 100000, List.of()),
                        new CallBudget.Usage(0, 0, 60, 100000, List.of()));
        assertThat(planner.decide(claim, request).mode()).isEqualTo("预算保护");
        when(agent.run(eq(claim), eq("REPLAN"), anyString(), any(), eq(Proposal.class), any()))
                .thenThrow(new AgentClient.ModelFailure("TIMEOUT", false, "timeout"));
        var fallback = planner.decide(claim, request);
        assertThat(fallback.mode()).isEqualTo("模型异常回退");
        assertThat(fallback.assignments()).isEqualTo(expected);
    }
}
