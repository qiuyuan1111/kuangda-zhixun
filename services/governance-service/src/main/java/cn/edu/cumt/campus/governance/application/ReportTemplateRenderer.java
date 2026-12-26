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

@Component
public class ReportTemplateRenderer {

    private static final String CLASSPATH_PREFIX = "classpath:";

    private final String templateLocation;

    public ReportTemplateRenderer(
            @Value("${campus.governance.report.template:classpath:report-templates/default-v1.txt}")
            String templateLocation
    ) {
        this.templateLocation = templateLocation;
    }

    public List<String> render(Map<String, String> values) {
        String template = loadTemplate();
        List<String> rendered = new ArrayList<>();
        for (String line : template.split("\\R")) {
            if (line.isEmpty()) {
                continue;
            }
            String expanded = line;
            for (Map.Entry<String, String> entry : values.entrySet()) {
                expanded = expanded.replace("{" + entry.getKey() + "}", entry.getValue() == null ? "" : entry.getValue());
            }
            for (String part : expanded.split("\\R")) {
                if (!part.isBlank()) {
                    rendered.add(part);
                }
            }
        }
        return rendered;
    }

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
