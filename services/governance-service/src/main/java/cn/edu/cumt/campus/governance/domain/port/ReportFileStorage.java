package cn.edu.cumt.campus.governance.domain.port;

import java.util.Optional;

/**
 * 报告文件私有存储端口。
 */
public interface ReportFileStorage {

    /**
     * 将内容写入私有存储。
     *
     * @param objectKey 私有存储对象键
     * @param content 入参 {@code content}
     */
    void store(String objectKey, byte[] content);

    /**
     * 读取私有存储内容，不存在时返回空 Optional。
     *
     * @param objectKey 私有存储对象键
     * @return 处理结果或查询结果
     */
    Optional<byte[]> load(String objectKey);
}
