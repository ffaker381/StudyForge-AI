package dev.studyforge.knowledge;

import dev.studyforge.document.SourceParser.Chunk;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Conservative, extractive local mode. A near neighbour alone never proves equivalence. */
public final class Knowledge {
    private Knowledge() {}

    private static final Pattern VERSION = Pattern.compile("(?i)(?:v|版本\\s*)(\\d+(?:\\.\\d+)*)");
    private static final Pattern SENTENCE = Pattern.compile("[^。！？!?\\r\\n]+[。！？!?]?");
    private static final Pattern COUNT =
            Pattern.compile("(?:重试|再投递?|再试|重投|重发)(?:上限|次数|最多|为|是|可|不超过|:|：)*(\\d+)(次|回)");
    private static final Pattern DEFINITION =
            Pattern.compile("^(.{2,32}?)(?:是指|指的是|是|用于|包括|指|：|:)");

    public record Candidate(
            String concept,
            String scope,
            String facet,
            String canonical,
            String value,
            int start,
            int end,
            String quote) {}

    public record Source(
            long chunkId, int seq, String filename, String location, String hash, Candidate item) {}

    public record Merged(
            Source first, List<Source> sources, String relation, String review, String group) {}

    public static String version(String input) {
        var m = VERSION.matcher(input);
        return m.find() ? "v" + m.group(1) : "";
    }

    public static Map<Integer, List<Candidate>> extract(List<Chunk> chunks) {
        var result = new LinkedHashMap<Integer, List<Candidate>>();
        String inherited = "";
        for (var chunk : chunks) {
            String header = version(chunk.heading());
            if (!chunk.heading().isBlank()) inherited = header;
            String body = chunk.text();
            var items = new ArrayList<Candidate>();
            result.put(chunk.seq(), items);
            // A short standalone title in TXT can supply scope but is not a proposition.
            if (body.length() <= 70 && body.matches(".*(?:笔记|手册|教程|文档|讲义|说明书)$")) {
                if (!version(body).isEmpty()) inherited = version(body);
                continue;
            }
            var matcher = SENTENCE.matcher(body);
            while (matcher.find()) {
                String text = matcher.group().strip();
                if (text.codePoints().noneMatch(Character::isLetterOrDigit)) continue;
                int start = body.indexOf(text, matcher.start());
                String scope = version(text);
                if (scope.isBlank()) scope = inherited;
                var item = classify(text, start, scope, chunk.heading());
                if (item.start() >= 0
                        && body.substring(item.start(), item.end()).equals(item.quote()))
                    items.add(item);
            }
        }
        return result;
    }

    // Normalize comparison keys only. Quotes and their original UTF-16 offsets never change.
    private static final Pattern PASSIVE =
            Pattern.compile(
                    "^([\\p{L}\\d_.-]{1,32}?)(?:会)?在([\\p{L}\\d_.-]{2,36}后)被(释放|删除|清理|关闭|重置|移除|更新)$");
    private static final Pattern OBLIGATION =
            Pattern.compile(
                    "^([\\p{L}\\d_.-]{1,20}?)(应|必须)在([\\p{L}\\d_.-]{2,30}后)(生成|创建|删除|释放|清理|关闭|重置|移除|更新)$");
    private static final Pattern EXPIRY =
            Pattern.compile("^([\\p{L}\\d_.-]{1,30}?)(?:会)?在([\\d.]+(?:毫秒|秒|分钟|小时|天))后过期$");
    private static final Pattern SETTING =
            Pattern.compile(
                    "(?<![\\dvV.])(\\d{1,18}(?:\\.\\d{1,9})?)(毫秒|秒钟?|分钟|小时|天|次|个|条|MB|GB|%)(?!\\d)");

    private static Candidate classify(String text, int start, String scope, String heading) {
        String normalized = text.replaceAll("\\s+", "").replaceAll("[。.!！]$", "");
        String numbers = FactRules.numbers(normalized);
        normalized = OBLIGATION.matcher(normalized).replaceFirst("$3$2$4$1");
        var passive = PASSIVE.matcher(normalized);
        if (passive.matches()) normalized = passive.group(2) + passive.group(3) + passive.group(1);
        numbers = EXPIRY.matcher(numbers).replaceFirst("$1有效期为$2");
        var count = COUNT.matcher(numbers);
        String facet = "TEXT", value = "", key = normalized;
        var definition = DEFINITION.matcher(normalized);
        String concept =
                definition.find()
                        ? definition.group(1)
                        : heading.isBlank()
                                ? normalized.substring(0, Math.min(24, normalized.length()))
                                : heading;
        // A definition and its expansion can be identical even when the file headings differ.
        var defined = Pattern.compile("^([^，,。]{2,36}?)(?:是指|指的是|是|指)(.+)$").matcher(normalized);
        boolean hasDefinition = defined.matches() && !defined.group(1).endsWith("不");
        if (hasDefinition) {
            concept = defined.group(1);
            key = concept + "是" + defined.group(2);
        }
        // Compare permissions using the same definition form as the other claims.
        // "是指" and "指的是" must not become different permission subjects.
        var permission = FactRules.permission(key);
        if (permission != null) {
            if (!hasDefinition) concept = permission.subject();
            facet = permission.facet();
            value = permission.value();
            key = facet + "=" + value + (normalized.contains("暂不支持") ? ":TEMP" : "");
        } else if (numbers.matches(".*(?:重试|再投|再试|重投|重发|首次投递|共投递|投递成功).*")) {
            concept = "消息重试策略";
            if (count.find() && !numbers.matches(".*(?:不能|禁止|不可|不得|至少|不少于|不允许|并非|不是).*")) {
                facet = "RETRIES";
                value = count.group(1);
                String qualifier =
                        numbers.substring(0, count.start())
                                .replaceFirst("^v[0-9.]+", "")
                                .replaceAll("默认配置下|默认情况下|默认|首次投递失败后|首次失败后|首投失败|还|能|最多|可|，|,", "");
                String tail =
                        numbers.substring(count.end())
                                .replaceFirst("^[，,]?(?:不含|不包括)首次(?:投递)?$", "");
                if (numbers.contains("含首次") && !numbers.contains("不含首次")) facet = "TOTAL";
                facet += ":" + qualifier + ":" + tail;
                key = facet + "=" + value;
            } else if (numbers.matches(".*(?:含首次|共投递|总投递).*\\d+(?:次|回).*")) {
                facet = "TOTAL";
            } else if (numbers.matches(".*(?:成功|完成).*(?:停止|终止|不再).*")) {
                facet = "STOP";
                if (numbers.matches("(?:投递)?成功(?:后)?(?:即|立即|就)?(?:停止|终止|不再)重试"))
                    key = "STOP_ON_SUCCESS";
            }
        } else {
            var numeric = SETTING.matcher(numbers);
            if (numeric.find()) {
                String prefix = numbers.substring(0, numeric.start());
                String unit = numeric.group(2);
                String base = FactRules.unit(unit);
                facet = "SETTING:" + prefix + base + numbers.substring(numeric.end());
                value = FactRules.amount(numeric.group(1), unit).toPlainString();
                key = facet + "=" + value;
                if (!hasDefinition && !prefix.isBlank()) concept = prefix;
            }
        }
        if (facet.equals("TEXT") && key.equals(normalized) && !definition.reset().find())
            concept = normalized.substring(0, Math.min(48, normalized.length()));
        return new Candidate(
                shorten(concept), scope, facet, key, value, start, start + text.length(), text);
    }

    private static String shorten(String s) {
        return s.substring(0, Math.min(s.length(), 180)).replaceAll("\\p{Cs}$", "");
    }

    public static List<Merged> merge(List<Source> ordered, String goal) {
        record Identity(String concept, String scope, String key) {}
        record Slot(String concept, String scope, String facet) {}
        var groups = new LinkedHashMap<Identity, List<Source>>();
        var slots = new HashMap<Slot, Set<String>>();
        for (var src : ordered) {
            var c = src.item;
            groups.computeIfAbsent(
                            new Identity(c.concept, c.scope, c.canonical), k -> new ArrayList<>())
                    .add(src);
            if (!c.value.isEmpty())
                slots.computeIfAbsent(new Slot(c.concept, c.scope, c.facet), key -> new HashSet<>())
                        .add(c.value);
        }
        var conflicts =
                slots.entrySet().stream()
                        .filter(e -> e.getValue().size() > 1)
                        .map(Map.Entry::getKey)
                        .collect(Collectors.toSet());
        String target = version(goal);
        var result = new ArrayList<Merged>();
        var seen = new HashSet<String>();
        for (var sources : groups.values()) {
            var first = sources.getFirst();
            var c = first.item;
            boolean other = !target.isEmpty() && !c.scope.isEmpty() && !target.equals(c.scope);
            var slot = new Slot(c.concept, c.scope, c.facet);
            boolean conflict = conflicts.contains(slot);
            boolean derived =
                    c.facet.startsWith("TOTAL")
                            && conflicts.stream()
                                    .anyMatch(
                                            x ->
                                                    x.concept.equals(c.concept)
                                                            && x.scope.equals(c.scope)
                                                            && x.facet.startsWith("RETRIES"));
            boolean newTopic = seen.add(c.concept);
            String relation =
                    conflict
                            ? "CONFLICT"
                            : other
                                    ? "DIFFERENT_SCOPE"
                                    : sources.size() > 1
                                            ? "EQUIVALENT"
                                            : newTopic ? "UNRELATED" : "SUPPLEMENT";
            String review =
                    other
                            ? "OUT_OF_SCOPE"
                            : conflict ? "DISPUTED" : derived ? "DEPENDENT" : "ACCEPTED";
            String group =
                    conflict
                            ? UUID.nameUUIDFromBytes(
                                            slot.toString()
                                                    .getBytes(
                                                            java.nio.charset.StandardCharsets
                                                                    .UTF_8))
                                    .toString()
                            : null;
            result.add(new Merged(first, sources, relation, review, group));
        }
        return result;
    }
}
