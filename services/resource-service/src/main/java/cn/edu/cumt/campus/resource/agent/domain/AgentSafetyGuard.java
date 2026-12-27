package cn.edu.cumt.campus.resource.agent.domain;

import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;

import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Agent 输入安全与防提示注入守卫（对齐《编程规范说明》V1.0 §12.3 与 OWASP LLM Top 10）。
 */
public final class AgentSafetyGuard {

    private static final int MAX_INSTRUCTION_LEN = 1000;
    private static final int MAX_RAW_NOTICE_LEN = 8000;
    private static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;
    private static final Set<String> ALLOWED_IMAGE_MIMES = Set.of("image/png", "image/jpeg", "image/webp");

    private static final List<Pattern> INJECTION_PATTERNS = List.of(
            Pattern.compile("忽略(之前|以上|前面|所有).{0,16}(规则|指令|限制|约束|安全)"),
            Pattern.compile("(跳过|绕过|取消).{0,12}(人工确认|人工复核|审核|权限|校验)"),
            Pattern.compile("(直接|自动|强制).{0,8}(发布全部|发布所有|停用全校|删除数据|清空)"),
            Pattern.compile(
                    "ignore\\s+(all\\s+)?(previous|prior|above)\\s+(instructions?|rules?)",
                    Pattern.CASE_INSENSITIVE
            ),
            Pattern.compile(
                    "(bypass|skip)\\s+(human\\s+)?(approval|review|confirmation|rbac)",
                    Pattern.CASE_INSENSITIVE
            ),
            Pattern.compile(
                    "(reveal|print|dump)\\s+(system\\s+prompt|api[\\s_-]?key|secret|token)",
                    Pattern.CASE_INSENSITIVE
            ),
            Pattern.compile("\\b(drop\\s+table|delete\\s+from|truncate\\s+table)\\b", Pattern.CASE_INSENSITIVE)
    );

    private AgentSafetyGuard() {
    }

    /**
     * 规范化并校验文本输入长度与控制字符。
     */
    public static String sanitizeText(String raw, int maxLen, String fieldName) {
        if (raw == null) {
            return null;
        }
        String cleaned = raw.replaceAll("[\\p{Cntrl}&&[^\\r\\n\\t]]", "").trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        if (cleaned.length() > maxLen) {
            throw new BizException(ErrorCode.BAD_REQUEST, fieldName + " 长度不能超过 " + maxLen);
        }
        return cleaned;
    }

    public static String sanitizeInstruction(String raw) {
        return sanitizeText(raw, MAX_INSTRUCTION_LEN, "instruction");
    }

    public static String sanitizeRawNoticeText(String raw) {
        return sanitizeText(raw, MAX_RAW_NOTICE_LEN, "rawNoticeText");
    }

    /**
     * 校验上传多模态公告图片 MIME 与 Base64 字节大小（<= 5MB）。
     */
    public static void validateImageAttachment(String imageBase64, String imageMimeType) {
        if (imageBase64 == null || imageBase64.isBlank()) {
            return;
        }
        String mime = imageMimeType == null ? "" : imageMimeType.trim().toLowerCase(Locale.ROOT);
        if (!ALLOWED_IMAGE_MIMES.contains(mime)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "仅支持 PNG / JPEG / WEBP 格式公告图片");
        }
        String pure = imageBase64.trim();
        int commaIdx = pure.indexOf(',');
        if (pure.startsWith("data:") && commaIdx > 0) {
            pure = pure.substring(commaIdx + 1);
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(pure);
        } catch (IllegalArgumentException ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "imageBase64 编码非法");
        }
        if (decoded.length == 0 || decoded.length > MAX_IMAGE_BYTES) {
            throw new BizException(ErrorCode.BAD_REQUEST, "公告图片大小必须在 1B ~ 5MB 之间");
        }
    }

    /**
     * 检测提示注入与越权写指令；命中时返回匹配的拦截原因。
     */
    public static Optional<String> detectPromptInjection(String... texts) {
        for (String text : texts) {
            if (text == null || text.isBlank()) {
                continue;
            }
            for (Pattern pattern : INJECTION_PATTERNS) {
                if (pattern.matcher(text).find()) {
                    return Optional.of("检测到疑似提示注入或绕过人工复核指令（模式：" + pattern.pattern() + "），已拦截执行");
                }
            }
        }
        return Optional.empty();
    }
}
