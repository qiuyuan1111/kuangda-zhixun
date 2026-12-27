package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 加载并渲染报告文本模板占位符。
 */
@Component
public class ReportTemplateRenderer {

    private static final String CLASSPATH_PREFIX = "classpath:";

    private final String templateLocation;

    /**
     * 创建 {@link ReportTemplateRenderer} 实例并注入所需依赖。
     */
    public ReportTemplateRenderer(
            @Value("${campus.governance.report.template:classpath:report-templates/default-v1.txt}")
            String templateLocation
    ) {
        this.templateLocation = templateLocation;
    }

    /**
     * 按占位符渲染报告模板并返回非空行文本。
     *
     * @param values 入参 {@code values}
     * @return 处理结果或查询结果
     */
    public List<String> render(Map<String, String> values) {
        String template = loadTemplate();
        List<String> rendered = new ArrayList<>();
        for (String line : template.split("\\R")) {
            if (line.isEmpty()) {
                continue;
            }
            String expanded = line;
            for (Map.Entry<String, String> entry : values.entrySet()) {
                String replacement = entry.getValue() == null ? "" : entry.getValue();
                expanded = expanded.replace("{" + entry.getKey() + "}", replacement);
            }
            for (String part : expanded.split("\\R")) {
                if (!part.isBlank()) {
                    rendered.add(part);
                }
            }
        }
        return rendered;
    }

    /**
     * 返回当前报告模板位置配置。
     *
     * @return 处理结果或查询结果
     */
    public String templateLocation() {
        return templateLocation;
    }

    private String loadTemplate() {
        try {
            if (templateLocation.startsWith(CLASSPATH_PREFIX)) {
                ClassPathResource resource = new ClassPathResource(
                        templateLocation.substring(CLASSPATH_PREFIX.length()));
                return new String(resource.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            }
            return Files.readString(Path.of(templateLocation), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }
}
