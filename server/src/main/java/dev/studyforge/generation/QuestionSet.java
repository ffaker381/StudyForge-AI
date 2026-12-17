package dev.studyforge.generation;

import dev.studyforge.generation.StudyPack.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.function.Function;

/**
 * One instance per delivery. Compare only with accepted items, never with a transitive neighbour.
 */
final class QuestionSet {
    private record Seen(Long concept, String level, String answer, float[] vector) {}

    private final Function<String, float[]> embed;
    private final Set<String> stems = new HashSet<>();
    private final Set<String> evidence = new HashSet<>();
    private final List<Seen> accepted = new ArrayList<>();

    QuestionSet(Function<String, float[]> embed) {
        this.embed = embed;
    }

    static String hash(String stem) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(
                                            Critic.normalize(stem)
                                                    .getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    boolean add(Question q, Point p) {
        String key = hash(q.stem());
        if (stems.contains(key) || evidence.contains(p.id())) return false;
        String answer =
                Critic.normalize(
                        switch (q.type()) {
                            case "SINGLE" -> q.options().get(q.answer());
                            case "BOOLEAN" -> p.text();
                            default -> q.explanation();
                        });
        String level = q.type().equals("SHORT") ? "RECALL" : "RECOGNITION";
        float[] v = embed.apply(q.stem() + " " + answer);
        for (var other : accepted) {
            if (!Objects.equals(other.concept, p.conceptId())
                    || !other.level.equals(level)
                    || !other.answer.equals(answer)) continue;
            if (v.length == 0 || other.vector.length == 0 || cosine(v, other.vector) >= 0.9)
                return false;
        }
        stems.add(key);
        evidence.add(p.id());
        accepted.add(new Seen(p.conceptId(), level, answer, v));
        return true;
    }

    private static double cosine(float[] a, float[] b) {
        double dot = 0, n1 = 0, n2 = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            n1 += a[i] * a[i];
            n2 += b[i] * b[i];
        }
        return n1 == 0 || n2 == 0 ? 0 : dot / Math.sqrt(n1 * n2);
    }
}
