package dev.studyforge.generation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.knowledge.KnowledgeStore.Claim;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public record Plan(int revision, List<Chapter> chapters) {
    public record Chapter(
            String title, String focus, List<Long> conceptIds, int words, int questions) {}

    public record Job(String key, int chapter, int offset, int count) {
        public boolean book() {
            return offset < 0;
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    public static Plan read(String json) {
        if (json == null) return null;
        try {
            return JSON.readValue(json, Plan.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    public List<Job> jobs() {
        var jobs = new ArrayList<Job>();
        for (int i = 0; i < chapters.size(); i++) {
            var c = chapters.get(i);
            if (c.words > 0) jobs.add(new Job("CHAPTER:" + (i + 1), i, -1, 0));
            for (int start = 0; start < c.questions; start += 5)
                jobs.add(
                        new Job(
                                "QUIZ:" + (i + 1) + ":" + (1 + start / 5),
                                i,
                                start,
                                Math.min(5, c.questions - start)));
        }
        return jobs;
    }

    public static Set<Long> eligible(List<Claim> claims) {
        var ids = new LinkedHashSet<Long>();
        for (var c : claims) if ("ACCEPTED".equals(c.review())) ids.add(c.conceptId());
        return ids;
    }

    public void validate(List<Claim> claims, boolean handbook, boolean quiz) {
        if (chapters == null || chapters.isEmpty() || chapters.size() > 20)
            throw invalid("请设置 1 到 20 个章节");
        var valid = eligible(claims);
        var seen = new HashSet<Long>();
        int words = 0, questions = 0;
        for (var c : chapters) {
            if (c == null
                    || c.title == null
                    || c.title.isBlank()
                    || c.title.length() > 100
                    || c.focus == null
                    || c.focus.length() > 300) throw invalid("章节名称必填且最多 100 字，重点最多 300 字");
            if (c.conceptIds == null || c.conceptIds.isEmpty()) throw invalid("每章至少绑定一个有可用证据的知识点");
            for (var id : c.conceptIds) {
                if (!valid.contains(id)) throw invalid("知识点不属于当前项目或没有可用证据");
                if (!seen.add(id)) throw invalid("同一知识点只能分配给一个章节");
            }
            if (c.words < 0
                    || c.words > 100000
                    || c.questions < 0
                    || c.questions > 100
                    || (handbook ? c.words == 0 : c.words != 0)
                    || (!quiz && c.questions != 0)
                    || c.words + c.questions == 0) throw invalid("章节字数或题量与所选产物不匹配");
            words += c.words;
            questions += c.questions;
        }
        if (words > 100000 || questions > 100 || (quiz && questions == 0))
            throw invalid("总字数上限 10 万，题库总题量为 1 到 100");
    }

    public static ResponseStatusException invalid(String reason) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, reason);
    }
}
