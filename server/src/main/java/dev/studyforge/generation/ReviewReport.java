package dev.studyforge.generation;

import static dev.studyforge.generation.Critic.Verdict.PASS;

import dev.studyforge.generation.AgentExecutor.Part;
import dev.studyforge.generation.QualityReview.*;
import java.util.*;

record ReviewReport(
        int version,
        Plan plan,
        Map<String, Part> accepted,
        List<Trial> trials,
        Map<Long, String> names,
        int conflicts,
        List<String> adjustments,
        List<GoalReview.Check> goals) {
    private Coverage coverage(boolean book) {
        var expected = new LinkedHashSet<Long>();
        for (var chapter : plan.chapters())
            if ((book ? chapter.words() : chapter.questions()) > 0)
                expected.addAll(chapter.conceptIds());
        var seen = new HashSet<Long>();
        for (var job : plan.jobs())
            if (job.book() == book)
                accepted.get(job.key()).evidence().forEach(p -> seen.add(p.conceptId()));
        var missing =
                expected.stream()
                        .filter(id -> !seen.contains(id))
                        .map(id -> names.getOrDefault(id, "已失效知识点"))
                        .toList();
        return new Coverage(expected.size(), expected.size() - missing.size(), missing);
    }

    Summary summary() {
        var book = coverage(true);
        var quiz = coverage(false);
        int missing = 0, empty = 0, repairs = 0;
        var counts = new LinkedHashMap<String, Integer>();
        var last = new LinkedHashMap<String, Trial>();
        for (var trial : trials) {
            last.put(trial.key(), trial);
            if (trial.verdict() != PASS) counts.merge(trial.verdict().reason, 1, Integer::sum);
            else if (trial.round() > 0) repairs++;
        }
        for (var job : plan.jobs()) {
            var part = accepted.get(job.key());
            if (!job.book()) missing += job.count() - part.questions().size();
            else if (part.paragraphs().isEmpty()) empty++;
        }
        int excluded = (int) last.values().stream().filter(t -> t.verdict() != PASS).count();
        StringBuilder report =
                new StringBuilder("## 质量审核 · 版本 ")
                        .append(version)
                        .append("\n\n")
                        .append("- 手册知识点覆盖 ")
                        .append(display(book))
                        .append("\n")
                        .append("- 题库知识点覆盖 ")
                        .append(display(quiz))
                        .append("\n")
                        .append("- 未决冲突 ")
                        .append(conflicts)
                        .append(" 组，修复通过 ")
                        .append(repairs)
                        .append(" 项，排除 ")
                        .append(excluded)
                        .append(" 项，缺 ")
                        .append(missing)
                        .append(" 题，缺 ")
                        .append(empty)
                        .append(" 章。\n");
        if (!goals.isEmpty()) {
            report.append("- 学习目标核对（最多 8 项，仅核对成品与引用原句中的字面命中，需自行判断讲解深度）\n");
            for (var check : goals) {
                report.append("  - ")
                        .append(StudyPack.safe(check.term()))
                        .append(" · ")
                        .append(
                                check.evidenceId() == null
                                        ? "待核对，未找到共同命中"
                                        : "已命中，证据 " + StudyPack.safe(check.evidenceId()))
                        .append("\n");
            }
        } else report.append("- 学习目标未拆出可核对的短语，请人工核对。\n");
        adjustments.forEach(note -> report.append("- 局部重规划 · ").append(note).append("\n"));
        counts.forEach(
                (name, n) ->
                        report.append("- ").append(name).append(" · ").append(n).append(" 次\n"));
        last.values().stream()
                .filter(t -> t.verdict() != PASS)
                .forEach(
                        t ->
                                report.append("- ")
                                        .append(t.key())
                                        .append(" · ")
                                        .append(t.verdict().reason)
                                        .append("，未交付\n"));
        report.append("\n审核以已上传资料为依据，无法证明原始资料本身正确。\n\n");
        return new Summary(
                version,
                repairs,
                excluded,
                missing,
                empty,
                conflicts,
                book,
                quiz,
                counts,
                report.toString());
    }

    private String display(Coverage c) {
        return c.total() == 0
                ? "不适用"
                : c.covered()
                        + "/"
                        + c.total()
                        + (c.missing().isEmpty()
                                ? ""
                                : "，未覆盖 " + StudyPack.safe(String.join("、", c.missing())));
    }
}
