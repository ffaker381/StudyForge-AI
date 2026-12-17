package dev.studyforge.generation;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
public class PackExporter {
    private final ObjectMapper mapper;
    private final String template;

    public PackExporter(ObjectMapper mapper) throws IOException {
        this.mapper = mapper;
        template =
                new ClassPathResource("offline/quiz.html")
                        .getContentAsString(StandardCharsets.UTF_8);
    }

    public byte[] zip(StudyPack pack, long projectId, int version, Map<Long, String> concepts) {
        var refs = new HashSet<String>();
        for (var p : pack.points())
            if (!refs.add(p.id())) throw new IllegalStateException("Duplicate reference");
        var ids = new HashSet<String>();
        for (var q : pack.questions()) {
            if (!ids.add(q.id())
                    || Critic.structure(q) != Critic.Verdict.PASS
                    || !refs.contains(q.evidenceId()))
                throw new IllegalStateException("Invalid quiz item");
        }
        if (ids.size() > pack.requested()
                || (!pack.sections().isEmpty()
                        && pack.sections().stream().mapToInt(StudyPack.Section::delivered).sum()
                                != ids.size()))
            throw new IllegalStateException("Inconsistent quiz totals");
        for (var section : pack.sections())
            for (var p : section.paragraphs())
                if (!refs.contains(p.evidenceId()))
                    throw new IllegalStateException("Missing reference");
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            if (pack.handbook()) add(zip, "handbook.md", pack.markdown());
            if (pack.requested() > 0) {
                var data = mapper.<com.fasterxml.jackson.databind.node.ObjectNode>valueToTree(pack);
                data.put("version", version);
                data.set("concepts", mapper.valueToTree(concepts));
                String json = mapper.writeValueAsString(data).replace("<", "\\u003c");
                String html =
                        template.replace(
                                        "__PACK_KEY__",
                                        projectId
                                                + "-"
                                                + version
                                                + "-"
                                                + UUID.nameUUIDFromBytes(
                                                        json.getBytes(StandardCharsets.UTF_8)))
                                .replace("__PACK_DATA__", json);
                add(zip, "quiz.html", html);
            }
            add(zip, "report.md", pack.report());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return output.toByteArray();
    }

    private void add(ZipOutputStream zip, String name, String text) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
