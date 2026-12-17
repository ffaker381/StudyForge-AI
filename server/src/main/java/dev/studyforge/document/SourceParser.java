package dev.studyforge.document;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class SourceParser {
    public record Chunk(int seq, String heading, Integer page, int paragraph, String text) {}

    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.+)$");
    private final int limit;

    public SourceParser(@Value("${studyforge.text-limit}") int limit) {
        this.limit = limit;
    }

    public List<Chunk> parse(String type, byte[] bytes) {
        var collector = new Collector();
        try {
            if ("pdf".equals(type)) {
                readPdf(bytes, collector);
            } else {
                String text =
                        StandardCharsets.UTF_8
                                .newDecoder()
                                .decode(ByteBuffer.wrap(bytes))
                                .toString();
                if (text.indexOf('\0') >= 0) throw invalid("文件包含二进制数据，请使用 UTF-8 文本");
                collector.read(text.replaceFirst("^\uFEFF", ""), null, "md".equals(type));
            }
        } catch (InvalidPasswordException e) {
            throw invalid("暂不支持加密 PDF");
        } catch (IOException e) {
            throw invalid("pdf".equals(type) ? "无法解析 PDF，请检查文件是否损坏" : "请使用 UTF-8 编码保存文本");
        }
        if (collector.chunks.isEmpty()) throw invalid("未提取到可读正文，暂不支持扫描件或空文档");
        return collector.chunks;
    }

    private void readPdf(byte[] bytes, Collector collector) throws IOException {
        try (PDDocument pdf = Loader.loadPDF(bytes)) {
            if (pdf.isEncrypted()) throw invalid("暂不支持加密 PDF");
            if (pdf.getNumberOfPages() > 1000) throw invalid("PDF 超过 1000 页，请拆分后上传");
            // One pass, preserving the physical page number even across blank pages.
            var stripper =
                    new PDFTextStripper() {
                        final StringWriter buffer = new StringWriter();

                        @Override
                        protected void startPage(org.apache.pdfbox.pdmodel.PDPage page)
                                throws IOException {
                            super.startPage(page);
                            buffer.getBuffer().setLength(0);
                            output = buffer;
                        }

                        @Override
                        protected void endPage(org.apache.pdfbox.pdmodel.PDPage page)
                                throws IOException {
                            super.endPage(page);
                            collector.read(buffer.toString(), getCurrentPageNo(), false);
                        }
                    };
            stripper.writeText(pdf, Writer.nullWriter());
        }
    }

    private class Collector {
        private final List<Chunk> chunks = new ArrayList<>();
        private int chars;

        void read(String text, Integer page, boolean markdown) {
            chars += text.length();
            if (chars > limit) throw invalid("正文超过 " + limit + " 字符，请拆分后上传");
            String[] titles = new String[6];
            int paragraph = 0;
            var block = new StringBuilder();
            boolean code = false;
            for (String line : (text + "\n\n").split("\\R", -1)) {
                var m = HEADING.matcher(line.strip());
                boolean heading = markdown && !code && m.matches();
                if (heading || (line.isBlank() && !code)) {
                    if (!block.isEmpty()) {
                        var path =
                                String.join(
                                        " / ",
                                        Arrays.stream(titles).filter(Objects::nonNull).toList());
                        add(block.toString().strip(), path, page, ++paragraph);
                        block.setLength(0);
                    }
                    if (heading) {
                        int level = m.group(1).length() - 1;
                        Arrays.fill(titles, level, titles.length, null);
                        titles[level] = m.group(2).strip();
                    }
                } else {
                    if (markdown && line.stripLeading().startsWith("```")) code = !code;
                    block.append(line).append('\n');
                }
            }
            if (!block.isEmpty()) add(block.toString().strip(), "", page, ++paragraph);
        }

        private void add(String body, String heading, Integer page, int paragraph) {
            if (body.codePoints().noneMatch(Character::isLetterOrDigit)) return;
            if (heading.length() > 500)
                heading = heading.substring(0, 499).replaceAll("\\p{Cs}$", "") + "…";
            for (int start = 0; start < body.length(); ) {
                if (chunks.size() >= 5000) throw invalid("段落过多，请拆分后上传");
                int end = Math.min(body.length(), start + 1600);
                if (end < body.length()) {
                    int stop =
                            Math.max(
                                    body.lastIndexOf('。', end - 1),
                                    body.lastIndexOf('\n', end - 1));
                    if (stop > start + 800) end = stop + 1;
                    if (Character.isHighSurrogate(body.charAt(end - 1))) end--;
                }
                chunks.add(
                        new Chunk(
                                chunks.size() + 1,
                                heading,
                                page,
                                paragraph,
                                body.substring(start, end)));
                start = end;
            }
        }
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, message);
    }
}
