package dev.studyforge.generation;

import static dev.studyforge.generation.Critic.Verdict.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import dev.studyforge.generation.StudyPack.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class CriticTest {
    @Test
    void verbatimSourceNeedsNoModelAndStillRequiresMatchingId() {
        var model = mock(AgentClient.class);
        when(model.remote()).thenReturn(true);
        var judge = new Critic(model);
        var point = new Point("E1", 1, "教材", "缓存有效期为 30 秒。");
        assertThat(judge.paragraph(null, new Paragraph(point.text(), "E2"), point))
                .isEqualTo(INVALID_CITATION);
        assertThat(judge.paragraph(null, new Paragraph(point.text(), "E1"), point)).isEqualTo(PASS);
        verify(model, never()).run(any(), anyString(), anyString(), any(), any(), any());
    }

    final AgentClient client = mock(AgentClient.class);
    final Critic critic = new Critic(client);
    final Point source = new Point("E1", 1, "第 1 段", "最多自动重试 3 次。", 1L, List.of());
    final Question correct = StudyPack.question(source, 1);

    private Question with(List<String> options, Integer answer) {
        return new Question("Q1", "SINGLE", correct.stem(), options, answer, "保密解析", "E1");
    }

    @Test
    void definitionPrecedesInternalConditionAndLabelsCannotHideDuplicateChoices() {
        var point = new Point("E1", 1, "第 1 段", "缓存击穿是指热点记录过期时大量请求同时访问底层存储。", 1L, List.of());
        assertThat(StudyPack.question(point, 1).stem()).contains("「缓存击穿」");
        assertThat(Critic.structure(with(List.of("A. 同一项", "B．同一项", "C. 选项三", "D. 选项四"), 0)))
                .isEqualTo(OPTIONS);
        assertThat(
                        Critic.structure(
                                new Question(
                                        "Q1", "SINGLE", "缓存命中", correct.options(), 1, "参考", "E1")))
                .isEqualTo(FORMAT);
    }

    @Test
    void singleChoiceStemCannotCopyEvidenceAsTheQuestion() {
        var copy =
                new Question(
                        "Q1",
                        "SINGLE",
                        source.text(),
                        correct.options(),
                        correct.answer(),
                        "解析",
                        "E1");
        when(client.remote()).thenReturn(true);
        doReturn(new Critic.Decision("SUPPORTED", List.of(correct.answer()), null))
                .when(client)
                .run(isNull(), eq("CRITIC"), anyString(), any(), eq(Critic.Decision.class), any());
        assertThat(critic.grade(null, copy, source)).isEqualTo(FORMAT);
        var shortCopy =
                new Question("Q2", "SHORT", source.text(), List.of(), -1, source.text(), "E1");
        assertThat(critic.grade(null, shortCopy, source)).isEqualTo(FORMAT);
        var ref =
                new Point(
                        "E1", 1, "文档", "立即关闭是指 shutdownNow 尝试中断执行中的任务，并返回未执行任务列表。", 1L, List.of());
        var hint =
                new Question(
                        "Q3",
                        "SHORT",
                        "shutdownNow 会尝试中断执行中的任务，并返回未执行任务列表，该行为是什么？",
                        List.of(),
                        -1,
                        ref.text(),
                        "E1");
        assertThat(critic.grade(null, hint, ref)).isEqualTo(FORMAT);
        var valid =
                new Question("Q4", "SHORT", "根据资料，“立即关闭”具体指什么？", List.of(), -1, ref.text(), "E1");
        assertThat(critic.grade(null, valid, ref)).isEqualTo(PASS);
    }

    @Test
    void rejectsExtraAssertionsAndDroppedConditionsEvenWhenJudgeWouldAgree() {
        var ref = new Point("E1", 1, "文档", "线程池尚未关闭时，提交线程执行任务。", 1L, List.of());
        var bool =
                new Question("Q1", "BOOLEAN", "提交线程会执行拒绝的任务。", List.of("一致", "不一致"), 0, "复核", "E1");
        when(client.remote()).thenReturn(true);
        doReturn(new Critic.Decision("SUPPORTED", List.of(), true))
                .when(client)
                .run(isNull(), eq("CRITIC"), anyString(), any(), eq(Critic.Decision.class), any());
        assertThat(critic.grade(null, bool, ref)).isEqualTo(INSUFFICIENT_EVIDENCE);
        var attempt = new Point("E1", 1, "文档", "立即关闭时尝试中断运行中的任务。", 1L, List.of());
        var certain =
                new Question("Q2", "BOOLEAN", "立即关闭时会中断运行中的任务。", bool.options(), 0, "复核", "E1");
        assertThat(critic.grade(null, certain, attempt)).isEqualTo(INSUFFICIENT_EVIDENCE);
        assertThat(critic.paragraph(null, new Paragraph(ref.text() + "线程池永远不会关闭。", "E1"), ref))
                .isEqualTo(INSUFFICIENT_EVIDENCE);
    }

    @Test
    void malformedAnswerDoesNotInvalidateWholeBatch() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var quiz =
                json.readValue(
                        "{\"questions\":[{\"answer\":{}},"
                                + json.writeValueAsString(correct)
                                + "]}",
                        AgentExecutor.Quiz.class);
        assertThat(Critic.structure(quiz.questions().getFirst())).isEqualTo(FORMAT);
        assertThat(quiz.questions().getLast()).isEqualTo(correct);
    }

    @Test
    void derivesAnswerFromTextAndRejectsInvalidOptions() {
        assertThat(critic.grade(null, correct, source)).isEqualTo(PASS);
        assertThat(critic.grade(null, with(correct.options(), (correct.answer() + 1) % 4), source))
                .isEqualTo(WRONG_ANSWER);
        assertThat(critic.grade(null, with(List.of("3", " ３", "2", "5"), 0), source))
                .isEqualTo(OPTIONS);
        assertThat(critic.grade(null, with(correct.options(), null), source)).isEqualTo(FORMAT);
        assertThat(critic.grade(null, with(correct.options(), 4), source)).isEqualTo(FORMAT);
        assertThat(critic.grade(null, correct, null)).isEqualTo(INVALID_CITATION);
        assertThat(critic.paragraph(null, new Paragraph("最多自动重试 5 次。", "E1"), source))
                .isEqualTo(CONTRADICTION);
        var bool =
                new Question(
                        "Q2",
                        "BOOLEAN",
                        "以下表述是否与所引原文一致？\n最多自动重试 3 次",
                        List.of("一致", "不一致"),
                        1,
                        "不应泄漏",
                        "E1");
        assertThat(critic.grade(null, bool, source)).isEqualTo(WRONG_ANSWER);
    }

    @Test
    void remoteJudgeCannotSeeAnswerOrExplanationAndCanReportAmbiguity() {
        when(client.remote()).thenReturn(true);
        doAnswer(
                        invocation -> {
                            Critic.Prompt prompt = invocation.getArgument(3);
                            assertThat(prompt.reference()).isNull();
                            assertThat(prompt.toString()).doesNotContain("保密解析", "answer=");
                            return new Critic.Decision("SUPPORTED", List.of(0, 1), null);
                        })
                .when(client)
                .run(isNull(), eq("CRITIC"), anyString(), any(), eq(Critic.Decision.class), any());
        assertThat(critic.grade(null, with(correct.options(), correct.answer()), source))
                .isEqualTo(MULTIPLE_ANSWERS);
    }

    @Test
    void rejectsDuplicateAcrossBatchesOnlyWhenAnswerConceptAndLevelMatch() {
        var bank = new QuestionSet(text -> new float[] {1, 2, 3});
        assertThat(bank.add(correct, source)).isTrue();
        var other = new Point("E2", 2, "第 2 段", "默认最多重投三回。", 1L, List.of());
        var paraphrase =
                new Question(
                        "Q2",
                        "SINGLE",
                        "最多重投多少次？",
                        correct.options(),
                        correct.answer(),
                        "参考原文",
                        "E2");
        assertThat(bank.add(paraphrase, other)).isFalse();
        assertThat(bank.add(correct, other)).isFalse();
        var different = new Point("E3", 3, "第 3 段", "日志保留 3 天。", 2L, List.of());
        assertThat(bank.add(paraphrase, different)).isTrue();
    }
}
