package dev.studyforge.generation;

import static dev.studyforge.generation.Critic.Verdict.*;

import dev.studyforge.knowledge.FactRules;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Conservative veto for explicit quantities, polarity reversals and missing preconditions. */
final class EvidenceRules {
    private EvidenceRules() {}

    private static final Pattern QUANTITY =
            Pattern.compile(
                    "(?<![0-9.])(?:(最多|至多|不超过|至少|不少于|超过|少于|小于|大于)[\\p{IsHan}]{0,6})?(\\d{1,15}(?:\\.\\d{1,15})?)(毫秒|秒钟?|分钟|小时|天|次|回|个|条|%|ms|s\\b|mib|kib|mb|gb|kb|字节)");
    private static final Pattern CONDITION =
            Pattern.compile("(?:仅当|只有|如果|若|除非)([^,。!?]{1,60}?)(?:时[,，]?|,|才|否则)");
    private static final Pattern NEGATION =
            Pattern.compile("(?:不能|不可|禁止|不得|不允许|无法|不会|没有|并非|不支持|不接受|不执行|不保证|未关闭|尚未)");

    private record Quantity(String bound, String unit, BigDecimal value) {}

    private static List<Quantity> quantities(String text) {
        var result = new ArrayList<Quantity>();
        var matcher = QUANTITY.matcher(text);
        while (matcher.find()) {
            var bound =
                    switch (matcher.group(1) == null ? "" : matcher.group(1)) {
                        case "最多", "至多", "不超过" -> "<=";
                        case "至少", "不少于" -> ">=";
                        case "超过", "大于" -> ">";
                        case "小于", "少于" -> "<";
                        default -> "";
                    };
            String unit = matcher.group(3);
            result.add(
                    new Quantity(
                            bound, FactRules.unit(unit), FactRules.amount(matcher.group(2), unit)));
        }
        return result;
    }

    static Critic.Verdict check(String evidence, String statement) {
        String source = Critic.normalize(evidence), claim = Critic.normalize(statement);
        if (source.equals(claim)) return PASS;
        source = FactRules.numbers(source);
        claim = FactRules.numbers(claim);
        var aRule = FactRules.permission(source);
        var bRule = FactRules.permission(claim);
        if (aRule != null
                && bRule != null
                && aRule.facet().equals(bRule.facet())
                && !aRule.value().equals(bRule.value())) return CONTRADICTION;
        if (source.startsWith("只有")
                && !source.contains("才")
                && source.contains("可以")
                && !claim.contains(source.substring(2, source.indexOf("可以"))))
            return INSUFFICIENT_EVIDENCE;
        int prerequisite = source.indexOf("后才");
        if (prerequisite > 0 && !claim.contains(source.substring(0, prerequisite)))
            return INSUFFICIENT_EVIDENCE;
        var before = quantities(source);
        var after = quantities(claim);
        if (before.isEmpty() && !after.isEmpty()) return INSUFFICIENT_EVIDENCE;
        if (!after.isEmpty()) {
            for (var q : after) {
                var matching =
                        before.stream()
                                .filter(v -> v.unit.equals(q.unit) && v.value.equals(q.value))
                                .toList();
                if (matching.isEmpty()) return CONTRADICTION;
                if (matching.stream().noneMatch(v -> v.bound.equals(q.bound))) {
                    if (q.bound.equals("<=")
                            && source.contains("容量为")
                            && matching.stream().anyMatch(v -> v.bound.isEmpty())
                            && before.size() == 1) continue;
                    if (q.bound.isEmpty()) return INSUFFICIENT_EVIDENCE;
                    return CONTRADICTION;
                }
            }
            if (before.size() > 1 && before.size() == after.size() && !before.equals(after))
                return INSUFFICIENT_EVIDENCE;
        }
        var condition = CONDITION.matcher(source);
        while (condition.find()) {
            if (!claim.contains(condition.group(1))) return INSUFFICIENT_EVIDENCE;
            if (condition.group().startsWith("除非") && !claim.contains("除非"))
                return INSUFFICIENT_EVIDENCE;
        }
        if (NEGATION.matcher(source).find() != NEGATION.matcher(claim).find()) {
            String a = positiveForm(source), b = positiveForm(claim);
            if (a.length() >= 3 && b.length() >= 3 && (a.contains(b) || b.contains(a)))
                return CONTRADICTION;
        }
        return PASS; // No deterministic veto. The independent judge must still accept.
    }

    private static String positiveForm(String text) {
        return text.replaceAll("不能|无法|可以|不可|能|不会|会|并非|并不|尚未|不得|禁止|没有|允许|不|未|[,。!?]", "");
    }
}
