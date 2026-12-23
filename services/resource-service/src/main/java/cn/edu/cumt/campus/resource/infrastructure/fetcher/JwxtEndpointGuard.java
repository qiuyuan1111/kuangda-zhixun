package cn.edu.cumt.campus.resource.infrastructure.fetcher;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Locale;

/**
 * 教务采集目标地址校验与本地会话文件权限加固工具。
 * 默认仅允许 HTTPS 与白名单主机（jwxt.cumt.edu.cn），仅在显式开启 opt-in 开关时允许 HTTP，
 * 并强制查询/导出接口同源，防止 Cookie 被误发至非目标主机或跨源地址。
 */
public final class JwxtEndpointGuard {

    public static final String DEFAULT_JWXT_HOST = "jwxt.cumt.edu.cn";
    private static final Logger log = LoggerFactory.getLogger(JwxtEndpointGuard.class);
    private static final int DEFAULT_HTTPS_PORT = 443;
    private static final int DEFAULT_HTTP_PORT = 80;

    private JwxtEndpointGuard() {
    }

    /**
     * 校验教务目标 URL 的协议与主机白名单。
     */
    public static URI validateEndpoint(String rawUrl, List<String> allowedHosts,
                                       boolean allowInsecureHttp) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("教务目标 URL 不能为空");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("教务目标 URL 格式非法: " + rawUrl, ex);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (scheme.isEmpty() || host.isEmpty()) {
            throw new IllegalArgumentException("教务目标 URL 必须包含协议与主机名: " + rawUrl);
        }

        List<String> effectiveHosts = (allowedHosts == null || allowedHosts.isEmpty())
                ? List.of(DEFAULT_JWXT_HOST) : allowedHosts;
        boolean hostAllowed = effectiveHosts.stream()
                .filter(h -> h != null && !h.isBlank())
                .anyMatch(h -> h.trim().equalsIgnoreCase(host));
        if (!hostAllowed) {
            throw new IllegalArgumentException("教务目标主机不在白名单内: " + host);
        }

        if ("https".equals(scheme)) {
            return uri;
        }
        if ("http".equals(scheme)) {
            if (!allowInsecureHttp) {
                throw new IllegalArgumentException(
                        "默认仅允许 HTTPS 教务地址，若校内教务站点仅支持 HTTP，"
                                + "请显式开启 JWXT_ALLOW_INSECURE_HTTP=true（仅限本机/受信网络）");
            }
            return uri;
        }
        throw new IllegalArgumentException("不支持的教务协议: " + scheme);
    }

    /**
     * 校验两个教务 URI 是否严格同源（协议、主机、有效端口一致），拒绝跨源携带 Cookie。
     */
    public static void validateSameOrigin(URI first, URI second) {
        String s1 = normalizeScheme(first);
        String s2 = normalizeScheme(second);
        String h1 = normalizeHost(first);
        String h2 = normalizeHost(second);
        int p1 = effectivePort(first, s1);
        int p2 = effectivePort(second, s2);
        if (!s1.equals(s2) || !h1.equals(h2) || p1 != p2) {
            throw new IllegalArgumentException("教务查询与导出地址必须同源，拒绝跨源发送 Cookie");
        }
    }

    /**
     * 将本地会话文件权限收紧为仅当前用户可读写（POSIX 0600，非 POSIX 平台做 best-effort 限制）。
     */
    public static void restrictOwnerOnlyPermissions(Path path) {
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException ex) {
            File file = path.toFile();
            boolean rCleared = file.setReadable(false, false);
            boolean rOwner = file.setReadable(true, true);
            boolean wCleared = file.setWritable(false, false);
            boolean wOwner = file.setWritable(true, true);
            log.debug("非 POSIX 文件系统，已执行 best-effort 权限收敛 path={} flags={}/{}/{}/{}",
                    path, rCleared, rOwner, wCleared, wOwner);
        } catch (IOException ex) {
            log.warn("收紧会话文件权限失败 path={} reason={}", path, ex.getMessage());
        }
    }

    private static String normalizeScheme(URI uri) {
        return uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
    }

    private static String normalizeHost(URI uri) {
        return uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
    }

    private static int effectivePort(URI uri, String scheme) {
        if (uri.getPort() != -1) {
            return uri.getPort();
        }
        return "https".equals(scheme) ? DEFAULT_HTTPS_PORT : DEFAULT_HTTP_PORT;
    }
}
