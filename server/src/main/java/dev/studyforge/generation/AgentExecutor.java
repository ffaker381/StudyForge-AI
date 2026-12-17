package dev.studyforge.generation;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import dev.studyforge.generation.StudyPack.*;
import dev.studyforge.knowledge.KnowledgeStore;
import dev.studyforge.knowledge.KnowledgeStore.Claim;
import dev.studyforge.task.Tasks;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class AgentExecutor {
    private final AgentClient agent;
    private final CallBudget budget;
    private final EvidenceSelector selector;
    private final KnowledgeStore knowledge;

    public record Part(
            List<Point> evidence,
            List<Paragraph> paragraphs,
            List<Question> questions,
            boolean degraded) {}

    record Text(
            @JsonDeserialize(contentUsing = ParagraphReader.class) List<Paragraph> paragraphs) {}

    record Quiz(@JsonDeserialize(contentUsing = QuestionReader.class) List<Question> questions) {}

    // Decode one element at a time so a wrong field type cannot invalidate a valid sibling.
    static class QuestionReader extends JsonDeserializer<Question> {
        public Question deserialize(JsonParser parser, DeserializationContext context)
                throws java.io.IOException {
            JsonNode node = parser.readValueAsTree();
            if (!node.path("answer").isIntegralNumber()) return invalid();
            try {
                return parser.getCodec().treeToValue(node, Question.class);
            } catch (JsonProcessingException malformed) {
                return invalid();
            }
        }

        private Question invalid() {
            return new Question(null, null, null, null, null, null, null);
        }
    }

    static class ParagraphReader extends JsonDeserializer<Paragraph> {
        public Paragraph deserialize(JsonParser parser, DeserializationContext context)
                throws java.io.IOException {
            JsonNode node = parser.readValueAsTree();
            return new Paragraph(
                    node.path("text").textValue(), node.path("evidenceId").textValue());
        }
    }

    record Input(String evidenceId, long conceptId, String text, String type) {}

    static Point point(Claim c, int index) {
        String location =
                c.sources().stream()
                        .map(e -> e.filename() + " · " + e.location())
                        .collect(Collectors.joining(" / "));
        return new Point(
                "E" + index,
                c.sources().getFirst().seq(),
                location,
                c.statement(),
                c.conceptId(),
                c.sources());
    }

    public Part execute(Tasks.Claim task, String goal, Plan plan) {
        var job =
                plan.jobs().stream()
                        .filter(j -> j.key().equals(task.target()))
                        .findFirst()
                        .orElseThrow();
        var chapter = plan.chapters().get(job.chapter());
        String focus = chapter.focus().strip();
        var context = selector.select(task, plan, job.chapter(), goal);
        var available = new ArrayList<Point>();
        int n = 0;
        for (var c : knowledge.claims(task.project())) {
            if (!"ACCEPTED".equals(c.review())) continue;
            n++;
            if (!c.sources().isEmpty() && c.statement().equals(c.sources().getFirst().excerpt()))
                available.add(point(c, n));
        }
        var points = EvidenceSelector.order(chapter, available, context);
        if (job.book()) {
            var sources = EvidenceSelector.book(points, chapter.words());
            var data =
                    sources.stream()
                            .map(p -> new Input(p.id(), p.conceptId(), p.text(), "TEXT"))
                            .toList();
            var body =
                    agent.run(
                            task,
                            "CHAPTER",
                            """
                根据目标与重点，按 evidence 顺序逐条改写为面试复习要点。每条证据写一个自然段，保留关键条件、否定词和 API 名称。每段只能使用该条原文，禁止引入外部例子、标题或拼接其他证据。
                返回 {"paragraphs":[{"text":"段落","evidenceId":"E1"}]}。
                """,
                            Map.of("goal", goal, "chapter", chapter, "evidence", data),
                            Text.class,
                            () ->
                                    new Text(
                                            sources.stream()
                                                    .map(p -> new Paragraph(p.text(), p.id()))
                                                    .toList()));
            return new Part(
                    sources,
                    body.paragraphs() == null ? List.of() : body.paragraphs(),
                    List.of(),
                    context.degraded());
        }

        var sources = new ArrayList<Point>();
        var slots = new ArrayList<Question>();
        int ordinal = 0;
        for (var p : points) {
            if (p.text().length() > 300) continue;
            var q = StudyPack.question(p, ordinal + 1);
            if (q == null) continue;
            if (ordinal++ < job.offset()) continue;
            sources.add(p);
            slots.add(q);
            if (slots.size() == job.count()) break;
        }
        if (slots.isEmpty()) return new Part(List.of(), List.of(), List.of(), context.degraded());
        var data = new ArrayList<Input>();
        for (int i = 0; i < slots.size(); i++) {
            var p = sources.get(i);
            String type = slots.get(i).type();
            if (agent.remote())
                type =
                        switch ((job.offset() + i) % 3) {
                            case 0 -> "SINGLE";
                            case 1 -> "SHORT";
                            default -> "BOOLEAN";
                        };
            data.add(new Input(p.id(), p.conceptId(), p.text(), type));
        }
        var quiz =
                agent.run(
                        task,
                        "QUIZ",
                        """
            按 slots 的顺序每项生成一道本学科的练习题，照抄 evidenceId 和 type，编号 Q1、Q2 依次递增。
            SINGLE 题干问“下列哪一项……？”，不能把正确答案写进问题。四个简洁选项不带编号，恰好一个由原文支持。
            干扰项必须直接违背原文，不得仅截取正确答案的一部分。正确项保留尝试、可能、仅在等限定词。
            SHORT 只问原文给出的规则、条件或区别。不要询问原文没有说明的原因。BOOLEAN 给出一条可判断真假的完整陈述。
            explanation 简明解释原文依据，不能加入外部知识。仅输出
            {"questions":[{"id":"Q1","type":"SHORT","stem":"题干","options":[],"answer":-1,
            "explanation":"简明依据","evidenceId":"E1"}]}。
            SHORT 选项为空，答案下标 -1。SINGLE 四个选项，BOOLEAN 选项为一致、不一致，answer 用从 0 开始的整数下标，BOOLEAN 真为 0，假为 1。
            """,
                        Map.of("goal", goal, "focus", focus, "slots", data),
                        Quiz.class,
                        () -> new Quiz(slots));
        // Keep malformed items isolated for the Critic. Valid siblings must survive repair.
        return new Part(
                sources,
                List.of(),
                quiz.questions() == null ? List.of() : quiz.questions(),
                context.degraded());
    }

    public StudyPack assemble(
            long id,
            String title,
            String goal,
            String files,
            Plan plan,
            Map<String, Part> parts,
            String quality) {
        var all = knowledge.claims(id);
        var points = new LinkedHashMap<String, Point>();
        var questions = new ArrayList<Question>();
        var sections = new ArrayList<Section>();
        int total = 0;
        boolean degraded = false;
        var notes = new StringBuilder("## 章节交付\n\n");
        for (int i = 0; i < plan.chapters().size(); i++) {
            var chapter = plan.chapters().get(i);
            int before = questions.size();
            total += chapter.questions();
            var paragraphs = new ArrayList<Paragraph>();
            for (var job : plan.jobs()) {
                if (job.chapter() != i) continue;
                var part = Objects.requireNonNull(parts.get(job.key()));
                degraded |= part.degraded();
                part.evidence().forEach(p -> points.putIfAbsent(p.id(), p));
                paragraphs.addAll(part.paragraphs());
                for (var q : part.questions())
                    questions.add(
                            new Question(
                                    "Q" + (questions.size() + 1),
                                    q.type(),
                                    q.stem(),
                                    q.options(),
                                    q.answer(),
                                    q.explanation(),
                                    q.evidenceId()));
            }
            int count = questions.size() - before;
            sections.add(new Section(chapter.title(), paragraphs, chapter.questions(), count));
            notes.append("- ").append(StudyPack.safe(chapter.title()));
            if (!chapter.focus().isBlank())
                notes.append(" · 重点为").append(StudyPack.safe(chapter.focus()));
            notes.append(" · ")
                    .append(count)
                    .append("/")
                    .append(chapter.questions())
                    .append(" 题\n");
        }
        var usage = budget.read(id);
        notes.append("\n")
                .append(
                        agent.remote()
                                ? "模型 "
                                        + StudyPack.safe(agent.modelName())
                                        + " · "
                                        + AgentClient.PROMPT_VERSION
                                : "本地规则模拟")
                .append(" · ")
                .append(usage.calls())
                .append(" 次调用 · ")
                .append(usage.tokens())
                .append(" Token 计入预算\n\n");
        String summary = StudyPack.knowledgeReport(all, degraded);
        return new StudyPack(
                title,
                goal,
                files,
                sections.getFirst().title(),
                plan.chapters().stream().anyMatch(c -> c.words() > 0),
                total,
                List.copyOf(points.values()),
                questions,
                notes + quality + summary,
                sections);
    }
}
