package dev.studyforge.generation;

import dev.studyforge.generation.Critic.Verdict;
import dev.studyforge.generation.StudyPack.Point;
import dev.studyforge.task.Tasks.Claim;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** The only editable output is a mapping from failed question slots to verified evidence. */
@Component
@RequiredArgsConstructor
class ChapterReplanner {
    private final AgentClient agent;
    private final CallBudget budget;

    record Gap(String slot, Verdict reason, String previous) {}

    record Option(String evidenceId, long concept, String text, boolean uncovered) {}

    record Request(String chapter, String focus, List<Gap> gaps, List<Option> options) {}

    record Assignment(String slot, String evidenceId) {}

    record Proposal(List<Assignment> assignments) {}

    record Decision(String mode, List<Assignment> assignments) {}

    Decision plan(
            Claim task,
            ReviewCheckpoints.Session saved,
            int chapterIndex,
            int round,
            Plan.Chapter chapter,
            List<Gap> gaps,
            List<Point> candidates,
            Set<Long> covered) {
        var options =
                candidates.stream()
                        .filter(p -> chapter.conceptIds().contains(p.conceptId()))
                        .limit(12)
                        .map(
                                p ->
                                        new Option(
                                                p.id(),
                                                p.conceptId(),
                                                p.text(),
                                                !covered.contains(p.conceptId())))
                        .toList();
        var request = new Request(chapter.title(), chapter.focus(), List.copyOf(gaps), options);
        return saved.compute(
                "CHAPTER:" + (chapterIndex + 1),
                round,
                "REPLAN",
                request,
                Decision.class,
                () -> decide(task, request));
    }

    Decision decide(Claim task, Request request) {
        var local = allocate(request);
        if (local.isEmpty() || !agent.remote() || request.options.size() < 2)
            return new Decision("规则分配", local);
        var usage = budget.read(task.project());
        // Leave room for the actual repairs and their independent review.
        if (usage.maxCalls() - usage.calls() < 1 + local.size() * 2
                || usage.maxTokens() - usage.tokens() < 18000) return new Decision("预算保护", local);
        try {
            var proposal =
                    agent.run(
                            task,
                            "REPLAN",
                            """
            你只能为本章失败题位重新分配证据。不得修改章节或题量。按 reason 修正，优先选择 uncovered 的证据。
            逐项给出 slot 和 evidenceId，只能选择 options 中未分配的编号，不能重复使用，避免造成原失败的 previous。
            需要分配的题位为 required。仅返回 {"assignments":[{"slot":"原题位","evidenceId":"证据编号"}]}。
            """,
                            Map.of(
                                    "request",
                                    request,
                                    "required",
                                    local.stream().map(Assignment::slot).toList()),
                            Proposal.class,
                            () -> new Proposal(local));
            if (valid(request, local, proposal)) return new Decision("模型分配", proposal.assignments);
            return new Decision("无效方案回退", local);
        } catch (CallBudget.Exhausted exhausted) {
            return new Decision("预算保护", local);
        } catch (AgentClient.ModelFailure unavailable) {
            if (Set.of("INTERRUPTED", "DEADLINE").contains(unavailable.code)) throw unavailable;
            return new Decision("模型异常回退", local);
        }
    }

    static List<Assignment> allocate(Request input) {
        var options =
                input.options.stream()
                        .sorted(Comparator.comparing(Option::uncovered).reversed())
                        .toList();
        var owners = new HashMap<String, Gap>();
        for (var gap : input.gaps) augment(gap, options, owners, new HashSet<>());
        var bySlot = new HashMap<String, String>();
        owners.forEach((id, gap) -> bySlot.put(gap.slot, id));
        return input.gaps.stream()
                .filter(g -> bySlot.containsKey(g.slot))
                .map(g -> new Assignment(g.slot, bySlot.get(g.slot)))
                .toList();
    }

    // Follow an alternating path only if an earlier assignment can move to a free option.
    private static boolean augment(
            Gap gap, List<Option> options, Map<String, Gap> owners, Set<String> visited) {
        for (var option : options) {
            String id = option.evidenceId;
            if (!eligible(gap, id) || !visited.add(id)) continue;
            Gap displaced = owners.get(id);
            if (displaced == null || augment(displaced, options, owners, visited)) {
                owners.put(id, gap);
                return true;
            }
        }
        return false;
    }

    private static boolean eligible(Gap gap, String id) {
        return !Objects.equals(id, gap.previous);
    }

    static boolean valid(Request input, List<Assignment> expected, Proposal proposal) {
        if (proposal == null
                || proposal.assignments == null
                || proposal.assignments.size() != expected.size()) return false;
        var required = new HashSet<String>();
        expected.forEach(a -> required.add(a.slot));
        var allowed = new HashSet<String>();
        input.options.forEach(o -> allowed.add(o.evidenceId));
        for (var a : proposal.assignments) {
            if (a == null || !required.remove(a.slot) || !allowed.remove(a.evidenceId))
                return false;
            if (input.gaps.stream()
                    .noneMatch(g -> g.slot.equals(a.slot) && eligible(g, a.evidenceId)))
                return false;
        }
        return required.isEmpty();
    }
}
