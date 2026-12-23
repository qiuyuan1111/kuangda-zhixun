package cn.edu.cumt.campus.resource.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.Instant;

/**
 * 归档原件与副本元数据实体（表 {@code source_file}），仅保存对象键与校验摘要。
 */
@Entity
@Table(name = "source_file")
public class SourceFileEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "file_id", nullable = false, unique = true, length = 36)
    private String fileId;

    @Column(name = "task_id", nullable = false, length = 36)
    private String taskId;

    @Column(name = "notice_id", length = 36)
    private String noticeId;

    @Column(name = "file_role", nullable = false, length = 32)
    private String fileRole;

    @Column(name = "obs_bucket", nullable = false, length = 64)
    private String obsBucket;

    @Column(name = "obs_object_key", nullable = false, length = 512)
    private String obsObjectKey;

    @Column(name = "original_filename", nullable = false, length = 255)
    private String originalFilename;

    @Column(name = "content_type", nullable = false, length = 128)
    private String contentType;

    @Column(name = "file_size_bytes", nullable = false)
    private long fileSizeBytes;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "sha256_checksum", nullable = false, length = 64)
    private String sha256Checksum;

    @JdbcTypeCode(SqlTypes.LONGVARCHAR)
    @Column(name = "query_info_meta")
    private String queryInfoMeta;

    @Column(name = "access_policy", nullable = false, length = 32)
    private String accessPolicy = "ADMIN_ONLY";

    @Column(name = "uploaded_by", nullable = false, length = 64)
    private String uploadedBy;

    @Column(name = "upload_mode", nullable = false, length = 16)
    private String uploadMode;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    public Long getId() { return id; }
    public String getFileId() { return fileId; }
    public void setFileId(String fileId) { this.fileId = fileId; }
    public String getTaskId() { return taskId; }
    public void setTaskId(String taskId) { this.taskId = taskId; }
    public String getNoticeId() { return noticeId; }
    public void setNoticeId(String noticeId) { this.noticeId = noticeId; }
    public String getFileRole() { return fileRole; }
    public void setFileRole(String fileRole) { this.fileRole = fileRole; }
    public String getObsBucket() { return obsBucket; }
    public void setObsBucket(String obsBucket) { this.obsBucket = obsBucket; }
    public String getObsObjectKey() { return obsObjectKey; }
    public void setObsObjectKey(String obsObjectKey) { this.obsObjectKey = obsObjectKey; }
    public String getOriginalFilename() { return originalFilename; }
    public void setOriginalFilename(String originalFilename) { this.originalFilename = originalFilename; }
    public String getContentType() { return contentType; }
    public void setContentType(String contentType) { this.contentType = contentType; }
    public long getFileSizeBytes() { return fileSizeBytes; }
    public void setFileSizeBytes(long fileSizeBytes) { this.fileSizeBytes = fileSizeBytes; }
    public String getSha256Checksum() { return sha256Checksum; }
    public void setSha256Checksum(String sha256Checksum) { this.sha256Checksum = sha256Checksum; }
    public String getQueryInfoMeta() { return queryInfoMeta; }
    public void setQueryInfoMeta(String queryInfoMeta) { this.queryInfoMeta = queryInfoMeta; }
    public String getAccessPolicy() { return accessPolicy; }
    public void setAccessPolicy(String accessPolicy) { this.accessPolicy = accessPolicy; }
    public String getUploadedBy() { return uploadedBy; }
    public void setUploadedBy(String uploadedBy) { this.uploadedBy = uploadedBy; }
    public String getUploadMode() { return uploadMode; }
    public void setUploadMode(String uploadMode) { this.uploadMode = uploadMode; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
