package dev.studyforge.generation;

import dev.studyforge.generation.StudyPack.Point;
import java.util.*;

/** Assign distinct verified sources to as many failed questions in a chapter as possible. */
final class RepairMatcher {
    private RepairMatcher() {}

    record Gap(String slot, String previous) {}

    static Map<String, Point> match(
            List<Gap> gaps, Collection<Point> candidates, Set<Long> covered) {
        var options =
                candidates.stream()
                        .sorted(Comparator.comparing(p -> covered.contains(p.conceptId())))
                        .toList();
        var owners = new HashMap<String, Gap>();
        for (var gap : gaps) augment(gap, options, owners, new HashSet<>());
        var result = new HashMap<String, Point>();
        for (var option : options) {
            var gap = owners.get(option.id());
            if (gap != null) result.put(gap.slot(), option);
        }
        return result;
    }

    // Only displace an earlier question if it can move to a free source.
    private static boolean augment(
            Gap gap, List<Point> options, Map<String, Gap> owners, Set<String> visited) {
        for (var option : options) {
            String id = option.id();
            if (id.equals(gap.previous()) || !visited.add(id)) continue;
            Gap displaced = owners.get(id);
            if (displaced == null || augment(displaced, options, owners, visited)) {
                owners.put(id, gap);
                return true;
            }
        }
        return false;
    }
}
