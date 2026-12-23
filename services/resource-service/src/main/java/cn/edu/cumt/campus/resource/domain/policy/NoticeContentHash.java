package cn.edu.cumt.campus.resource.domain.policy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;

/**
 * 统一的公告内容摘要算法（NoticeUploadUseCase 与 NoticeReviewUseCase 共用），
 * 仅对未删除且已匹配实体教室的行按 roomId 排序拼接并计算 SHA-256，确保同一数据集无论行序或错误行如何摘要完全一致。
 */
public final class NoticeContentHash {

    public record RowEntry(String rowStatus, String matchedRoomId, Integer academicSeatCount) {
    }

    private NoticeContentHash() {
    }

    public static String compute(Collection<RowEntry> rows) {
        StringBuilder canonical = new StringBuilder();
        if (rows != null) {
            rows.stream()
                    .filter(r -> r != null && !"REMOVED".equals(r.rowStatus())
                            && r.matchedRoomId() != null && !r.matchedRoomId().isBlank())
                    .sorted(Comparator.comparing(RowEntry::matchedRoomId))
                    .forEach(r -> canonical.append(r.matchedRoomId())
                            .append(':')
                            .append(r.academicSeatCount() == null ? "" : r.academicSeatCount())
                            .append(';'));
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
