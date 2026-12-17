package dev.studyforge.generation;

import dev.studyforge.document.SourceParser.Chunk;
import dev.studyforge.knowledge.KnowledgeStore.Claim;
import dev.studyforge.knowledge.KnowledgeStore.Evidence;
import dev.studyforge.retrieval.Retrieval;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Extractive baseline for the single-chapter milestone. All answers come from the source. */
public record StudyPack(
        String title,
        String goal,
        String filename,
        String chapter,
        boolean handbook,
        int requested,
        List<Point> points,
        List<Question> questions,
        String analysis,
        List<Section> sections) {
    public record Paragraph(String text, String evidenceId) {}

    public record Section(String title, List<Paragraph> paragraphs, int requested, int delivered) {}

    public StudyPack {
        if (sections == null) sections = List.of();
    }

    public record Point(
            String id,
            int seq,
            String location,
            String text,
            Long conceptId,
            List<Evidence> sources) {
        public Point {
            if (sources == null) sources = List.of();
        }

        public Point(String id, int seq, String location, String text) {
            this(id, seq, location, text, null, List.of());
        }
    }

    public record Question(
            String id,
            String type,
            String stem,
            List<String> options,
            Integer answer,
            String explanation,
            String evidenceId) {}

    private static final Pattern BREAK = Pattern.compile("(?<=[。！？!?])|(?<=\\.)\\s+|\\R");
    private static final Pattern NUMBER =
            Pattern.compile("(?<![\\p{IsLatin}\\d.])\\d{1,6}(?!\\d|\\.\\d)");
    private static final Pattern DEFINITION =
            Pattern.compile("^(.{2,24}?)(?:是指|指的是|是|用于|包括|指)(.{3,})$");
    private static final Pattern CONDITION = Pattern.compile("^(.{2,24}?[后时])(?:，|,)?(.{3,})$");
    private static final Pattern TERM =
            Pattern.compile("[\\p{IsLatin}][\\p{IsLatin}\\d_]{2,}|[\\p{IsHan}]{2,4}");

    public static StudyPack build(
            String title,
            String goal,
            String name,
            boolean handbook,
            int targetWords,
            int requested,
            List<Chunk> chunks) {
        var points = new ArrayList<Point>();
        var questions = new ArrayList<Question>();
        var seen = new HashSet<String>();
        int remaining = targetWords;
        for (Chunk chunk : chunks) {
            if (points.size() >= 200 || (remaining <= 0 && questions.size() >= requested)) break;
            for (String sentence : BREAK.split(chunk.text())) {
                if (points.size() >= 200) break;
                String text = sentence.strip();
                if (text.isBlank() || text.codePoints().noneMatch(Character::isLetterOrDigit))
                    continue;
                if (!seen.add(chunk.heading() + "\n" + text)) continue;
                var point = new Point("E" + (points.size() + 1), chunk.seq(), locate(chunk), text);
                Question q =
                        questions.size() < requested && text.length() <= 300
                                ? question(point, questions.size() + 1)
                                : null;
                if (q == null && remaining <= 0 && !points.isEmpty()) continue;
                points.add(point);
                if (q != null) questions.add(q);
                remaining -= text.length();
                if (remaining <= 0 && questions.size() >= requested) break;
            }
        }
        return new StudyPack(
                title,
                goal,
                name,
                chapterName(chunks),
                handbook,
                requested,
                points,
                questions,
                null,
                List.of());
    }

    public static StudyPack fromClaims(
            String title,
            String goal,
            String filenames,
            String chapter,
            boolean handbook,
            int words,
            int requested,
            List<Claim> claims,
            Retrieval.Result context) {
        var points = new ArrayList<Point>();
        var questions = new ArrayList<Question>();
        var relevant =
                context.hits().stream().map(Retrieval.Hit::chunkId).collect(Collectors.toSet());
        var eligible =
                claims.stream()
                        .filter(c -> c.review().equals("ACCEPTED"))
                        .sorted(
                                Comparator.comparing(
                                        c ->
                                                c.sources().stream()
                                                        .noneMatch(
                                                                e ->
                                                                        relevant.contains(
                                                                                e.chunkId()))))
                        .toList();
        for (var claim : eligible) {
            if (points.size() >= 200 || (words <= 0 && questions.size() >= requested)) break;
            var ref = claim.sources().getFirst();
            String location =
                    claim.sources().stream()
                            .map(e -> e.filename() + " · " + e.location())
                            .collect(Collectors.joining(" / "));
            var point =
                    new Point(
                            "E" + (points.size() + 1),
                            ref.seq(),
                            location,
                            claim.statement(),
                            claim.conceptId(),
                            claim.sources());
            var q =
                    questions.size() < requested && point.text().length() <= 300
                            ? question(point, questions.size() + 1)
                            : null;
            if (q == null && words <= 0) continue;
            points.add(point);
            if (q != null) questions.add(q);
            words -= point.text().length();
        }
        return new StudyPack(
                title,
                goal,
                filenames,
                chapter,
                handbook,
                requested,
                points,
                questions,
                knowledgeReport(claims, context.degraded()),
                List.of());
    }

    static String knowledgeReport(List<Claim> claims, boolean degraded) {
        int total = claims.stream().mapToInt(c -> c.sources().size()).sum();
        var report =
                new StringBuilder("## 知识归并与检索\n\n")
                        .append(total)
                        .append(" 处证据归并为 ")
                        .append(claims.size())
                        .append(" 条陈述，合并 ")
                        .append(total - claims.size())
                        .append(" 处重复来源。\n\n")
                        .append(degraded ? "检索降级，向量索引未就绪或服务不可用，使用绑定证据和关键词。" : "已使用绑定证据、关键词与向量混合检索。")
                        .append("\n\n");
        for (var c : claims)
            if (!c.review().equals("ACCEPTED")) {
                String reason =
                        switch (c.review()) {
                            case "DISPUTED" -> "未决冲突";
                            case "DEPENDENT" -> "依赖争议结论";
                            default -> "不在目标版本";
                        };
                report.append("- ")
                        .append(reason)
                        .append(" · ")
                        .append(safe(c.scope()))
                        .append(" · ")
                        .append(safe(c.statement()))
                        .append(" （")
                        .append(
                                c.sources().stream()
                                        .map(e -> safe(e.filename() + " · " + e.location()))
                                        .collect(Collectors.joining(" / ")))
                        .append("）\n");
            }
        return report.toString();
    }

    public static String chapterName(List<Chunk> chunks) {
        return chunks.stream()
                .map(Chunk::heading)
                .filter(h -> !h.isBlank())
                .map(h -> h.split(" / ")[0])
                .findFirst()
                .orElse("核心知识摘录");
    }

    public static String locate(Chunk chunk) {
        if (chunk.page() != null) return "第 " + chunk.page() + " 页 · 第 " + chunk.paragraph() + " 段";
        return (chunk.heading().isBlank() ? "" : chunk.heading() + " · ")
                + "第 "
                + chunk.paragraph()
                + " 段";
    }

    public static Question question(Point point, int index) {
        String text = point.text();
        if (text.codePoints().filter(Character::isLetterOrDigit).count() < 7) return null;
        String id = "Q" + index;
        var number = NUMBER.matcher(text);
        if (number.find()) {
            int n = Integer.parseInt(number.group());
            var choices = new ArrayList<String>();
            choices.add(number.group());
            for (int i = Math.max(0, n - 2); choices.size() < 4; i++) {
                if (i != n) choices.add(String.valueOf(i));
            }
            Collections.shuffle(choices, new Random(text.hashCode()));
            return new Question(
                    id,
                    "SINGLE",
                    "补全原文中的数字：" + number.replaceFirst("____"),
                    choices,
                    choices.indexOf(number.group()),
                    "原文数值为 " + number.group() + "。",
                    point.id());
        }
        var definition = DEFINITION.matcher(text);
        if (definition.matches() && !definition.group(1).endsWith("不")) {
            return new Question(
                    id,
                    "SHORT",
                    "请根据原文解释「" + definition.group(1) + "」的含义。",
                    List.of(),
                    -1,
                    text,
                    point.id());
        }
        var condition = CONDITION.matcher(text);
        if (condition.matches()) {
            return new Question(
                    id,
                    "SHORT",
                    "根据原文，" + condition.group(1) + "会发生什么？",
                    List.of(),
                    -1,
                    condition.group(2),
                    point.id());
        }
        if (index % 3 == 2 && text.length() < 150) {
            // A literal source match, not a judgement about the truth of the original claim.
            String excerpt = text.replaceFirst("[。！？.!?]$", "");
            boolean same = (text.hashCode() & 1) == 0;
            String statement = same ? excerpt : "以下说法不成立：「" + excerpt + "」";
            return new Question(
                    id,
                    "BOOLEAN",
                    "以下表述是否与所引原文一致？\n" + statement,
                    List.of("一致", "不一致"),
                    same ? 0 : 1,
                    "请对照原文核对表述及否定关系。",
                    point.id());
        }
        var term = TERM.matcher(text);
        if (!term.find()) return null;
        String answer = term.group();
        return new Question(
                id,
                "SHORT",
                "回忆原文中空缺的内容：\n" + term.replaceFirst("____"),
                List.of(),
                -1,
                answer,
                point.id());
    }

    public String report() {
        String shortfall =
                questions.size() < requested ? "\n> 题量不足。每条有效摘录最多出一题，过短、重复或无可用考点的内容已跳过。\n" : "";
        return "# 学习包报告\n\n- 来源："
                + safe(filename)
                + "\n- 提取摘录："
                + points.size()
                + " 条\n- 题量：计划 "
                + requested
                + " 道，交付 "
                + questions.size()
                + " 道\n"
                + shortfall
                + (analysis == null
                        ? "\n本次采用单文档固定大纲，按原文顺序摘录（最多 200 条），手册字数为软目标。超过 300 字符的长句不用于出题。"
                                + "未调用远程模型，Token 消耗为 0。未执行跨文档归并、知识覆盖评估或冲突审核。\n"
                        : "\n" + analysis + (sections.isEmpty() ? "\n采用本地规则抽取和出题，未调用远程模型。\n" : ""));
    }

    public String markdown() {
        var md =
                new StringBuilder("# ")
                        .append(safe(title))
                        .append("\n\n学习目标：")
                        .append(safe(goal))
                        .append("\n\n## 目录\n\n");
        if (sections.isEmpty()) {
            md.append("1. ")
                    .append(safe(chapter))
                    .append("\n2. 原文索引\n\n## 第一章　")
                    .append(safe(chapter))
                    .append("\n\n");
            for (var p : points)
                md.append("- ").append(safe(p.text())).append(" 〔").append(p.id()).append("〕\n");
        } else {
            int n = 0;
            for (var section : sections)
                md.append(++n).append(". ").append(safe(section.title())).append("\n");
            md.append(n + 1).append(". 原文索引\n");
            n = 0;
            for (var section : sections) {
                md.append("\n## 第 ")
                        .append(++n)
                        .append(" 章　")
                        .append(safe(section.title()))
                        .append("\n\n");
                for (var p : section.paragraphs())
                    md.append(safe(p.text())).append(" 〔").append(p.evidenceId()).append("〕\n\n");
            }
        }
        md.append("\n## 原文索引\n\n资料：").append(safe(filename)).append("\n\n");
        for (var p : points)
            md.append("- **")
                    .append(p.id())
                    .append("** · ")
                    .append(safe(p.location()))
                    .append(" · 片段 ")
                    .append(p.seq())
                    .append("\n");
        return md.toString();
    }

    public static String safe(String s) {
        return s.replaceAll("\\R", " ")
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\\", "\\\\")
                .replace("[", "\\[")
                .replace("]", "\\]")
                .replace("*", "\\*")
                .replace("_", "\\_")
                .replace("\u0060", "\\\u0060");
    }
}
