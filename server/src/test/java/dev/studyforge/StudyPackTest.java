package dev.studyforge;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.document.SourceParser;
import dev.studyforge.generation.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipInputStream;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class StudyPackTest {
    final SourceParser parser = new SourceParser(600000);

    @Test
    void keepsPageNumberAfterBlankPage() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (PDDocument pdf = new PDDocument()) {
            pdf.addPage(new PDPage());
            for (int page : List.of(2, 3)) {
                PDPage p = new PDPage();
                pdf.addPage(p);
                try (var writer = new PDPageContentStream(pdf, p)) {
                    writer.beginText();
                    writer.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    writer.newLineAtOffset(80, 700);
                    writer.showText("This is example page " + page);
                    writer.endText();
                }
            }
            pdf.save(out);
        }
        var chunks = parser.parse("pdf", out.toByteArray());
        assertThat(chunks).extracting(SourceParser.Chunk::page).containsExactly(2, 3);
        assertThat(chunks.getFirst().text()).isEqualTo("This is example page 2");
        assertThat(chunks.getLast().text()).isEqualTo("This is example page 3");
    }

    @Test
    void headingsAndParagraphNumbersAreIndependent() {
        String md = "# Queue\n\n## v2\n\n默认最多重试 3 次。\n\n投递成功后不再继续。";
        var chunks = parser.parse("md", md.getBytes(StandardCharsets.UTF_8));
        assertThat(chunks).hasSize(2);
        assertThat(StudyPack.locate(chunks.getLast())).isEqualTo("Queue / v2 · 第 2 段");
        var text = parser.parse("txt", "第一段\r\n\r\n第二段".getBytes(StandardCharsets.UTF_8));
        assertThat(StudyPack.locate(text.getLast())).isEqualTo("第 2 段");
    }

    @Test
    void reportsUnusableFiles() {
        assertThatThrownBy(() -> parser.parse("pdf", new byte[] {1, 2, 3}))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> parser.parse("txt", new byte[] {-1}))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> parser.parse("md", "  \n".getBytes()))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> new SourceParser(3).parse("txt", "test".getBytes()))
                .hasMessageContaining("超过");
    }

    @Test
    void offlinePackRespectsSelectionAndSafelyEncodesUserText() throws Exception {
        var chunks =
                parser.parse(
                        "txt", "首次失败后默认最多重试 3 次。\n\n成功后立即停止重试。".getBytes(StandardCharsets.UTF_8));
        var pack = StudyPack.build("复习", "</script><p>文本</p>", "笔记.txt", false, 0, 5, chunks);
        assertThat(pack.questions()).hasSize(2);
        var q = pack.questions().getFirst();
        assertThat(q.options().get(q.answer())).isEqualTo("3");
        assertThat(pack.report()).contains("交付 2 道", "题量不足");
        var quiz = unzip(pack);
        assertThat(quiz.get("quiz.html"))
                .contains("sf-1-3-")
                .isEqualTo(unzip(pack).get("quiz.html"));
        var invalid =
                new StudyPack(
                        pack.title(),
                        pack.goal(),
                        pack.filename(),
                        pack.chapter(),
                        false,
                        5,
                        List.of(),
                        pack.questions(),
                        pack.analysis(),
                        pack.sections());
        assertThatThrownBy(() -> unzip(invalid)).isInstanceOf(IllegalStateException.class);
        assertThat(quiz).containsOnlyKeys("quiz.html", "report.md");
        assertThat(quiz.get("quiz.html"))
                .doesNotContain("</script><p>文本")
                .contains("\\u003c/script>");
        var book = StudyPack.build("复习", "目标", "笔记.txt", true, 200, 0, chunks);
        var files = unzip(book);
        assertThat(files).containsOnlyKeys("handbook.md", "report.md");
        assertThat(files.get("handbook.md")).contains("E1", "第 1 段", "笔记.txt");
    }

    private Map<String, String> unzip(StudyPack pack) throws Exception {
        byte[] data = new PackExporter(new ObjectMapper()).zip(pack, 1, 3, Map.of());
        var entries = new HashMap<String, String>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                entries.put(
                        entry.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return entries;
    }
}
