package com.energy.common.observability.logdiag;

import com.energy.common.exception.BusinessException;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.List;

/**
 * 运行日志只读诊断配置（部署配置，不是 API/schema 契约）。
 *
 * <p>默认禁用；开启后仅允许读取配置目录内、且文件名匹配白名单的常规文件。
 * 不对租户/外部 agent 暴露本机任意路径。</p>
 */
@Component
@ConfigurationProperties(prefix = "energy.logdiag")
public class LogDiagProperties {

    /** 是否启用诊断读取（生产默认 false，需显式开启） */
    private boolean enabled = false;

    /**
     * 允许读取的日志文件所在目录（相对 JVM 工作目录或绝对路径）。
     * 默认 logs，与 LOG_PATH/logback 的 LOG_DIR 对应；部署时应填同一个目录。
     */
    private Path directory = Path.of("logs");

    /**
     * 允许读取的文件名 glob（仅文件名，不含路径分隔符；防止跨目录/任意文件读取）。
     * 必须包含错误日志文件才会给出错误聚合结果。
     */
    private List<String> filePatterns = List.of("energy-ems.log", "energy-ems-error.log",
            "energy-ems.*.log", "energy-ems-error.*.log");

    /** 单次扫描最多读取的字节数（防大文件拖垮后端） */
    private long maxScanBytes = 128L * 1024 * 1024;

    /** 单次最多返回的日志条目数（截断时返回 truncated=true） */
    private int maxResults = 200;

    /** 每次扫描最多解析的行数（含不匹配行） */
    private long maxLines = 1_000_000;

    /** 日志行允许的最大长度；超过截断（防超长堆栈撑爆响应） */
    private int maxLineChars = 2000;

    /** 是否允许通过出口接口把摘要推送到外部 webhook（仍需目标 URL 校验） */
    private boolean egressEnabled = false;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public Path getDirectory() { return directory; }
    public void setDirectory(Path directory) {
        if (directory == null) throw new BusinessException(500, "logdiag.directory 不能为空");
        this.directory = directory;
    }

    public List<String> getFilePatterns() { return filePatterns; }
    public void setFilePatterns(List<String> filePatterns) {
        if (filePatterns == null || filePatterns.isEmpty()) {
            throw new BusinessException(500, "logdiag.file-patterns 不能为空");
        }
        this.filePatterns = List.copyOf(filePatterns);
    }

    public long getMaxScanBytes() { return maxScanBytes; }
    public void setMaxScanBytes(long maxScanBytes) {
        if (maxScanBytes < 1024) throw new BusinessException(500, "logdiag.max-scan-bytes 至少 1024");
        this.maxScanBytes = maxScanBytes;
    }

    public int getMaxResults() { return maxResults; }
    public void setMaxResults(int maxResults) {
        if (maxResults < 1 || maxResults > 1000) throw new BusinessException(500, "logdiag.max-results 须在 1..1000");
        this.maxResults = maxResults;
    }

    public long getMaxLines() { return maxLines; }
    public void setMaxLines(long maxLines) {
        if (maxLines < 1) throw new BusinessException(500, "logdiag.max-lines 至少 1");
        this.maxLines = maxLines;
    }

    public int getMaxLineChars() { return maxLineChars; }
    public void setMaxLineChars(int maxLineChars) {
        if (maxLineChars < 200 || maxLineChars > 8000) throw new BusinessException(500, "logdiag.max-line-chars 须在 200..8000");
        this.maxLineChars = maxLineChars;
    }

    public boolean isEgressEnabled() { return egressEnabled; }
    public void setEgressEnabled(boolean egressEnabled) { this.egressEnabled = egressEnabled; }
}
