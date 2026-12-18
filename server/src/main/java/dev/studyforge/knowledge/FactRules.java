package dev.studyforge.knowledge;

import java.math.BigDecimal;
import java.util.regex.Pattern;

/** Comparison only. Never use normalized strings to locate a quote. */
public final class FactRules {
    private FactRules() {}

    private static final Pattern DEFINITION =
            Pattern.compile("^([^，,。！？!?]{2,36}?)(是指|指的是|是|指|用于|包括|：|:)(.+)$");

    public record Definition(String term, String verb, String body) {
        public boolean explicit() {
            return verb.equals("是指") || verb.equals("指的是");
        }
    }

    public static Definition definition(String text) {
        var match = DEFINITION.matcher(text);
        if (!match.matches() || match.group(1).strip().endsWith("不")) return null;
        return new Definition(match.group(1).strip(), match.group(2), match.group(3));
    }

    private static final String DIGITS = "零一二三四五六七八九";
    private static final Pattern NUMBER =
            Pattern.compile(
                    "(?<![零〇一二三四五六七八九十百千万两点半第\\d.])(?:半|[一二三四五六七八九两]百(?:零[一二三四五六七八九]|[一二三四五六七八九]十[一二三四五六七八九]?)?|[一二三四五六七八九]?十[一二三四五六七八九]?|[零一二三四五六七八九两])(?=毫秒|秒|分钟|小时|天|次|回|条|个)");

    public static String numbers(String text) {
        return NUMBER.matcher(text)
                .replaceAll(
                        m -> {
                            String n = m.group().replace('两', '二');
                            if (n.equals("半")) return "0.5";
                            int total = 0, digit = 0;
                            for (char c : n.toCharArray()) {
                                if (c == '百' || c == '十') {
                                    total += Math.max(1, digit) * (c == '百' ? 100 : 10);
                                    digit = 0;
                                } else digit = DIGITS.indexOf(c);
                            }
                            return Integer.toString(total + digit);
                        });
    }

    public static String unit(String unit) {
        return switch (unit) {
            case "毫秒", "秒", "秒钟", "s", "分钟", "小时", "天" -> "ms";
            case "回" -> "次";
            default -> unit;
        };
    }

    public static BigDecimal amount(String amount, String unit) {
        long factor =
                switch (unit) {
                    case "秒", "秒钟", "s" -> 1000;
                    case "分钟" -> 60000;
                    case "小时" -> 3600000;
                    case "天" -> 86400000;
                    default -> 1;
                };
        return new BigDecimal(amount).multiply(BigDecimal.valueOf(factor)).stripTrailingZeros();
    }

    public record Permission(String subject, String facet, String value) {}

    private static final Pattern PERMISSION =
            Pattern.compile("^(.{1,40}?)(暂不支持|不支持|支持|禁止|不允许|允许|不可以|不可|不能|不得|可以|有权|无权)(.+)$");

    public static Permission permission(String text) {
        var m = PERMISSION.matcher(text.replaceFirst("[。.!！]$", ""));
        if (!m.matches()) return null;
        String who = m.group(1), verb = m.group(2), action = m.group(3);
        boolean yes =
                verb.equals("支持") || verb.equals("允许") || verb.equals("可以") || verb.equals("有权");
        if (yes
                && !verb.equals("支持")
                && (who.matches("只有(?:管理员|教师|本人|所有者|负责人)") || who.matches("所有用户都?")))
            return new Permission(
                    "用户权限", "ROLE:" + action, who.startsWith("只有") ? who.substring(2) : "ALL");
        return new Permission(
                who,
                (verb.contains("支持") ? "SUPPORT:" : "ALLOW:") + who + ":" + action,
                yes ? "YES" : "NO");
    }
}
