package dev.studyforge.project;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.generation.*;
import dev.studyforge.generation.Plan.Chapter;
import dev.studyforge.knowledge.KnowledgeStore;
import dev.studyforge.task.Tasks.Claim;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
class PlanService {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final AgentClient agent;
    private final ProjectService projects;
    private final KnowledgeStore knowledge;

    Plan read(long id) {
        return Plan.read(
                db.queryForObject("SELECT plan_json FROM project WHERE id=?", String.class, id));
    }

    record Proposal(List<Group> chapters) {}

    record Group(String title, String focus, List<Integer> conceptIds) {}

    // The model groups concepts. Only Java allocates the requested totals and maps local IDs to
    // database IDs.
    static Plan allocate(Proposal proposal, List<Long> catalog, Project.Options opts) {
        var groups = proposal.chapters();
        if (groups == null
                || groups.isEmpty()
                || groups.size() > 20
                || groups.size() > (opts.handbook() ? opts.targetWords() : opts.questionCount()))
            throw Plan.invalid("规划章节数无效，请重新规划");
        var seen = new HashSet<Integer>();
        var chapters = new ArrayList<Chapter>();
        int used = 0;
        for (var group : groups) {
            if (group == null || group.conceptIds() == null || group.conceptIds().isEmpty())
                throw Plan.invalid("规划章缺少知识点");
            var ids = new ArrayList<Long>();
            for (var ref : group.conceptIds()) {
                if (ref == null || ref < 1 || ref > catalog.size() || !seen.add(ref))
                    throw Plan.invalid("规划包含重复或未知知识点");
                ids.add(catalog.get(ref - 1));
            }
            int words = share(opts.targetWords(), groups.size(), chapters.size());
            int questions;
            if (opts.questionCount() == catalog.size()) {
                questions = ids.size();
            } else if (opts.questionCount() < groups.size()) {
                questions = share(opts.questionCount(), groups.size(), chapters.size());
            } else {
                int extra = opts.questionCount() - groups.size();
                questions =
                        1
                                + extra * (used + ids.size()) / catalog.size()
                                - extra * used / catalog.size();
            }
            used += ids.size();
            chapters.add(new Chapter(group.title(), group.focus(), ids, words, questions));
        }
        if (used != catalog.size()) throw Plan.invalid("规划遗漏知识点，请重新规划");
        return new Plan(0, chapters);
    }

    Plan suggest(Claim job, Project project) {
        var opts = project.getOptions();
        var claims = knowledge.claims(job.project());
        var ids = Plan.eligible(claims);
        if (ids.isEmpty()) throw Plan.invalid("全部陈述存在争议或超出目标版本，请使用其他资料");
        var names = new LinkedHashMap<Long, String>();
        var conflicts = new ArrayList<String>();
        for (var c : claims) {
            if (ids.contains(c.conceptId())) names.put(c.conceptId(), c.concept());
            if ("DISPUTED".equals(c.review())) conflicts.add(c.statement());
        }
        if (agent.remote()) {
            var catalog = List.copyOf(names.keySet());
            var concepts = new LinkedHashMap<Integer, String>();
            for (int i = 0; i < catalog.size(); i++) concepts.put(i + 1, names.get(catalog.get(i)));
            var request =
                    Map.of(
                            "goal",
                            project.getGoal(),
                            "concepts",
                            concepts,
                            "maxChapters",
                            Math.min(
                                    20,
                                    opts.handbook() ? opts.targetWords() : opts.questionCount()));
            String prompt =
                    """
                你是复习大纲编辑。按 goal 的章节要求和知识主题为 concepts 分组，不超过 maxChapters 章。
                每个整数编号只出现一次，覆盖所有编号。每章标题精炼，focus 写出复习重点，禁止虚构 ID。
                只返回 {"chapters":[{"title":"章节名","focus":"重点","conceptIds":[1,2]}]}。
                """;
            // Re-issue once with a server-generated validation reason. Never echo raw model output.
            for (int attempt = 0; ; attempt++) {
                var proposal =
                        agent.run(
                                job,
                                "PLANNER",
                                prompt,
                                request,
                                Proposal.class,
                                () -> {
                                    throw new IllegalStateException("Expected model");
                                });
                try {
                    var plan = allocate(proposal, catalog, opts);
                    plan.validate(claims, opts.handbook(), opts.quiz());
                    return plan;
                } catch (ResponseStatusException invalid) {
                    if (invalid.getStatusCode().value() != 422) throw invalid;
                    if (attempt == 1)
                        throw new AgentClient.ModelFailure(
                                "INVALID_PLAN", true, "模型两次生成的大纲均未通过校验，请重试规划或更换模型");
                    prompt += "\n上次规划未通过校验：" + invalid.getReason() + "。请重新生成完整大纲。";
                }
            }
        }
        var data =
                Map.of(
                        "goal",
                        project.getGoal(),
                        "options",
                        opts,
                        "concepts",
                        names,
                        "conflicts",
                        conflicts);
        var suggestion =
                agent.run(
                        job,
                        "PLANNER",
                        """
                规划复习大纲，按目标组织概念，排除争议。返回 {"revision":0,"chapters":[{"title":"章节名",
                "focus":"重点","conceptIds":[1],"words":100,"questions":5}]}。
                仅使用提供的概念编号，每个编号分配一次。总字数和总题量必须等于 options。
                未选择手册时字数为0，未选择题库时题量为0，每章至少一种产物。
                """,
                        data,
                        Plan.class,
                        () -> local(project, names));
        suggestion.validate(claims, opts.handbook(), opts.quiz());
        if (suggestion.chapters().stream().mapToInt(Chapter::words).sum() != opts.targetWords()
                || suggestion.chapters().stream().mapToInt(Chapter::questions).sum()
                        != opts.questionCount()) throw Plan.invalid("规划结果与项目字数或题量不一致");
        return new Plan(0, suggestion.chapters());
    }

    private Plan local(Project project, LinkedHashMap<Long, String> names) {
        var opts = project.getOptions();
        var ids = new ArrayList<>(names.keySet());
        int count = Math.min(4, (ids.size() + 3) / 4);
        count = Math.min(count, opts.handbook() ? opts.targetWords() : opts.questionCount());
        var chapters = new ArrayList<Chapter>();
        for (int i = 0; i < count; i++) {
            var group = ids.subList(i * ids.size() / count, (i + 1) * ids.size() / count);
            String label = names.get(group.getFirst());
            if (label.length() > 72) label = label.substring(0, 72);
            if (group.size() > 1) label += "等 " + group.size() + " 个知识点";
            chapters.add(
                    new Chapter(
                            label,
                            "",
                            List.copyOf(group),
                            share(opts.targetWords(), count, i),
                            share(opts.questionCount(), count, i)));
        }
        return new Plan(0, chapters);
    }

    private static int share(int total, int count, int index) {
        return total / count + (index < total % count ? 1 : 0);
    }

    void write(long project, Plan plan) {
        try {
            db.update(
                    "UPDATE project SET plan_json=?,lock_version=lock_version+1 WHERE id=?",
                    json.writeValueAsString(plan),
                    project);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    @Transactional
    public Plan edit(long owner, long project, Plan draft) {
        var states =
                db.queryForList(
                        """
            SELECT status FROM project WHERE id=? AND user_id=? AND deleted_at IS NULL FOR UPDATE
            """,
                        String.class,
                        project,
                        owner);
        if (states.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "项目不存在");
        var current = read(project);
        if (!"WAIT_CONFIRM".equals(states.getFirst())
                || current == null
                || current.revision() != draft.revision())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "大纲已更新或冻结，请刷新后再操作");
        var opts = projects.get(owner, project).getOptions();
        draft.validate(knowledge.claims(project), opts.handbook(), opts.quiz());
        var saved = new Plan(current.revision() + 1, draft.chapters());
        write(project, saved);
        return saved;
    }
}
