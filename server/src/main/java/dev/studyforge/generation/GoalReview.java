package dev.studyforge.generation;

import dev.studyforge.generation.AgentExecutor.Part;
import java.util.*;

/**
 * Literal traceability only. Never let a distractor, unrelated explanation or heading prove
 * coverage.
 */
final class GoalReview {
    private GoalReview() {}

    record Check(String term, String evidenceId) {}

    static List<String> terms(String goal) {
        return Arrays.stream(goal.split("[、，,；;。！？\\r\\n]+"))
                .map(String::strip)
                .map(
                        t ->
                                t.replaceFirst(
                                        "^(?:重点|请)?(?:复习|掌握|了解|学习|理解|熟悉|对比|梳理|覆盖|包含|比较)\\s*[:：]?\\s*",
                                        ""))
                .filter(
                        t ->
                                t.length() >= 2
                                        && t.length() <= 48
                                        && t.codePoints().anyMatch(Character::isLetter))
                .distinct()
                .limit(8)
                .toList();
    }

    static List<String> queries(Plan.Chapter chapter, String goal) {
        String primary = EvidenceSelector.query(chapter, goal);
        var queries = new LinkedHashSet<String>();
        queries.add(primary);
        var targets = terms(goal);
        if (targets.size() > 1) {
            var topic = Critic.normalize(chapter.title() + " " + chapter.focus());
            targets.stream()
                    .sorted(Comparator.comparing(t -> !topic.contains(Critic.normalize(t))))
                    .limit(2)
                    .forEach(queries::add);
        }
        return List.copyOf(queries);
    }

    static List<Check> check(String goal, Collection<Part> accepted) {
        var terms = terms(goal);
        var matched = new HashMap<String, String>();
        for (var part : accepted) {
            var refs = new HashMap<String, String>();
            for (var p : part.evidence()) refs.put(p.id(), Critic.normalize(p.text()));
            for (var p : part.paragraphs()) match(terms, matched, refs, p.evidenceId(), p.text());
            for (var q : part.questions()) {
                if ("BOOLEAN".equals(q.type()) && q.answer() != 0) continue;
                match(terms, matched, refs, q.evidenceId(), q.stem());
                if ("SINGLE".equals(q.type()))
                    match(terms, matched, refs, q.evidenceId(), q.options().get(q.answer()));
                if ("SHORT".equals(q.type()))
                    match(terms, matched, refs, q.evidenceId(), q.explanation());
            }
        }
        return terms.stream().map(t -> new Check(t, matched.get(t))).toList();
    }

    private static void match(
            List<String> terms,
            Map<String, String> matched,
            Map<String, String> refs,
            String id,
            String text) {
        var source = refs.get(id);
        if (source == null) return;
        var content = Critic.normalize(text);
        for (var term : terms) {
            var key = Critic.normalize(term);
            if (source.contains(key) && content.contains(key)) matched.putIfAbsent(term, id);
        }
    }
}
