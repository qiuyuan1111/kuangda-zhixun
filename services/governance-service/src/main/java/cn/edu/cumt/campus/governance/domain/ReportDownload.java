package cn.edu.cumt.campus.governance.domain;

/**
 * 报告下载文件（文件名与内容字节）。
 */
public record ReportDownload(String filename, byte[] content) {
}
