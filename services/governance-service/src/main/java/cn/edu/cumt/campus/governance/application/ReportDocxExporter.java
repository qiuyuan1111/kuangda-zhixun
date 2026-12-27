package cn.edu.cumt.campus.governance.application;

import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 将报告文本行导出为私有 DOCX（OOXML）字节流。
 */
@Component
public class ReportDocxExporter {

    private static final int A4_WIDTH_TWIPS = 11906;
    private static final int A4_HEIGHT_TWIPS = 16838;

    private static final String CONTENT_TYPES = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
              <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
              <Default Extension="xml" ContentType="application/xml"/>
              <Override PartName="/word/document.xml"
                       ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
            </Types>
            """;

    private static final String RELS = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1"
                            Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument"
                            Target="word/document.xml"/>
            </Relationships>
            """;

    /**
     * 将报告文本行导出为 DOCX 字节数组。
     *
     * @param lines 入参 {@code lines}
     * @return 处理结果或查询结果
     */
    public byte[] export(List<String> lines) {
        StringBuilder body = new StringBuilder();
        boolean first = true;
        for (String line : lines) {
            body.append(paragraph(line, first));
            first = false;
        }
        String document = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">"
                + "<w:body>" + body + "<w:sectPr><w:pgSz w:w=\"" + A4_WIDTH_TWIPS
                + "\" w:h=\"" + A4_HEIGHT_TWIPS + "\"/></w:sectPr>"
                + "</w:body></w:document>";
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
                writeEntry(zip, "[Content_Types].xml", CONTENT_TYPES);
                writeEntry(zip, "_rels/.rels", RELS);
                writeEntry(zip, "word/document.xml", document);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("docx generation failed", e);
        }
    }

    private static void writeEntry(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static String paragraph(String text, boolean bold) {
        String escaped = escapeXml(text == null ? "" : text);
        String runProps = bold ? "<w:rPr><w:b/></w:rPr>" : "";
        return "<w:p><w:r>" + runProps + "<w:t xml:space=\"preserve\">" + escaped
                + "</w:t></w:r></w:p>";
    }

    private static String escapeXml(String value) {
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }
}
