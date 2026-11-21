package com.energy.common.observability.logdiag;

import com.energy.common.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** 只读诊断：将 Logback 事件与异常续行关联，提供有界证据及规则建议。 */
@Service
public class LogDiagService {
    private static final Logger log = LoggerFactory.getLogger(LogDiagService.class);
    private static final int MAX_KEYS = 10_000;
    private static final int MAX_FILES = 256;
    private static final int MAX_STACK_LINES = 40;
    private static final int MAX_STACK_CHARS = 8000;
    private static final String KEY_LIMIT = "聚合 key 达到上限，后续新类型不再聚合";
    private static final Pattern LINE = Pattern.compile(
            "^(?<time>\\d{4}-\\d{2}-\\d{2}T[^|]+)\\|(?<level>[A-Z]+)\\s*\\|[^|]*\\|[^|]*\\|[^|]*\\|"
                    + "thread=(?<thread>[^|]*)\\|traceId=(?<trace>[^|]*)\\|runId=(?<run>[^|]*)\\|"
                    + "task=(?<task>[^|]*)\\|tenantId=(?<tenant>[^|]*)\\|userId=(?<user>[^|]*)\\|"
                    + "httpMethod=(?<method>[^|]*)\\|path=(?<path>[^|]*)\\|(?<logger>[^|]*)\\|(?<msg>.*)$");
    private static final Pattern EVENT = Pattern.compile("event=([a-zA-Z0-9._-]{1,128})(?![a-zA-Z0-9._-])");
    private static final Pattern THROWABLE = Pattern.compile("([a-zA-Z][\\w.$]*(?:Exception|Error))(?=[:\\s]|$)");
    private static final Pattern LOCATION = Pattern.compile("\\bat\\s+(com\\.energy\\.[^\\s(]+\\([^)]*\\))");
    private static final Set<String> LEVELS = Set.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR");
    private static final Map<String, String[]> PLAYBOOK = Map.ofEntries(
            Map.entry("dependency.redis.unavailable", new String[]{"Redis 依赖不可用", "核查 Redis 连通性、连接池和超时；确认会话与降级路径是否可用"}),
            Map.entry("req.error.after.commit", new String[]{"响应已提交后的错误", "前移校验或缓冲响应；对照客户端状态与后端异常"}),
            Map.entry("req.unhandled.error", new String[]{"未处理异常", "查看关联异常的 rootCauseType 和 location，核实根因后修复"}),
            Map.entry("http.request.chain.failed", new String[]{"过滤器链异常", "检查过滤器与安全链路；对照关联堆栈"}),
            Map.entry("audit.write.failed", new String[]{"审计落库失败", "核查数据库连接与审计表容量；补齐该期间审计证据"}),
            Map.entry("audit.write.dropped", new String[]{"审计队列丢弃", "排查审计落库慢或关闭时序；核对丢弃计数并补审计"}),
            Map.entry("billing.schedule.query.failed", new String[]{"计费任务查询失败", "核查 SQL、连接池和租户上下文；修复后重跑任务"}),
            Map.entry("billing.schedule.completed", new String[]{"计费任务汇总", "检查 success/skipped/failed；failed>0 时按同 runId 查看逐站异常"}),
            Map.entry("strategy.evaluation.query.failed", new String[]{"策略评估查询失败", "核查 SQL 与连接池；修复后重跑评估"}),
            Map.entry("strategy.evaluation.completed", new String[]{"策略评估汇总", "检查成功、跳过、失败计数；按同 runId 查看逐站异常"}),
            Map.entry("alert.webhook.failed", new String[]{"告警 webhook 投递失败", "核查 bus 可用性与 webhook 目标；按 alert id 幂等补发"}),
            Map.entry("alert.event.publish.failed", new String[]{"告警事件总线投递失败", "核查 Kafka 和本实例直连推送结果，检查其他实例是否漏收该告警"}),
            Map.entry("workorder.outbox.send.failed", new String[]{"工单 outbox 投递失败", "核查 Kafka 和数据库，检查该行的发布状态、退避时间与尝试次数"}),
            Map.entry("workorder.outbox.ack.stale", new String[]{"工单 outbox 写回被拒", "核查该行是否已被其他实例接管或发布，检查中继处理时长与租约期限"}),
            Map.entry("workorder.outbox.serialize.failed", new String[]{"工单事件序列化失败", "工单事务已回滚。核查序列化异常，修复后重试原操作"}),
            Map.entry("lease.acquire.degraded", new String[]{"租约获取降级（fail-open）", "核查 Redis 连通性；降级期后台任务可能双跑，按 at-least-once 口径复核幂等"}),
            Map.entry("lease.release.degraded", new String[]{"租约释放降级", "释放失败由 TTL 到期兜底；核查 Redis 连通性与释放脚本"}),
            Map.entry("cluster.signal.send.failed", new String[]{"集群信号发送失败", "尽力信号不阻塞业务，他实例缓存按 TTL 收敛；核查 Redis pub/sub"}),
            Map.entry("cluster.signal.send.dropped", new String[]{"集群信号发送队列溢出", "检查批量变更频率与 Redis 发布延迟，核对远端缓存过期时间"}),
            Map.entry("cluster.signal.receive.invalid", new String[]{"集群信号报文非法", "校验通道内报文来源与格式；DB 权威数据不受影响"}),
            Map.entry("cluster.signal.listener.failed", new String[]{"集群信号本地监听器异常", "按缓存类型排查监听器，核对本实例缓存是否已刷新"}),
            Map.entry("simulator.yield.read.failed", new String[]{"模拟器让位标记读取失败", "核查 Redis 连通性及本地让位标记，检查是否仍有模拟数据上报"}),
            Map.entry("simulator.yield.write.failed", new String[]{"模拟器让位标记写入失败", "核查 Redis 写入与过期策略，检查其他实例是否继续上报模拟数据"}),
            Map.entry("mqtt.iec104.share.unsupported", new String[]{"共享订阅收到 IEC104 报文", "IEC104 须独立 MQTT 入口；该类帧已跳过，改专用入口或关闭 share-group"})
    );
    private final LogDiagProperties props;
    private final Semaphore scanPermit = new Semaphore(1);

    public LogDiagService(LogDiagProperties props) { this.props = props; }

    public Map<String, Object> describe() {
        return Map.of("enabled", props.isEnabled(), "egressEnabled", props.isEgressEnabled(),
                "directory", props.getDirectory().toString(), "filePatterns", props.getFilePatterns(),
                "maxResults", props.getMaxResults(), "maxScanBytes", props.getMaxScanBytes(),
                "queryFields", List.of("traceId", "runId", "task", "level", "contains", "start", "end", "limit"),
                "note", "主日志优先，ERROR 副本仅在没有主日志时扫描；本实例单次诊断，完整性见 warnings/truncated。");
    }

    public LogDiagDto.Result diagnose(LogDiagDto.Query query) {
        if (!props.isEnabled()) throw new BusinessException(503, "日志诊断未启用（需配置 energy.logdiag.enabled=true）");
        if (!scanPermit.tryAcquire()) throw new BusinessException(429, "日志诊断正在执行，请稍后重试");
        try {
            return scan(query == null ? new LogDiagDto.Query(null, null, null, null, null, null, null, 0) : query);
        } finally {
            scanPermit.release();
        }
    }

    private LogDiagDto.Result scan(LogDiagDto.Query query) {
        Filter filter = new Filter(query, props.getMaxResults());
        Scan scan = new Scan(filter);
        List<Path> files = candidateFiles(scan.warnings);
        if (!scan.warnings.isEmpty()) scan.truncated = true;
        LogScanReader.Budget budget = new LogScanReader.Budget(props.getMaxScanBytes());
        for (Path file : files) {
            if (budget.remaining() == 0) { budget.exhausted = true; break; }
            if (scan.lines >= props.getMaxLines()) { scan.warn("达到总行数上限，停止扫描"); break; }
            Record pending = null;
            try {
                long snapshotSize = Files.size(file);
                try (LogScanReader reader = new LogScanReader(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS),
                        snapshotSize, budget, props.getMaxLineChars())) {
                    scan.files++;
                    LogScanReader.Line line;
                    while (scan.lines < props.getMaxLines() && (line = reader.nextLine()) != null) {
                        scan.lines++;
                        if (line.clipped()) scan.warn("超长日志行已截断；返回证据可能不完整");
                        Matcher match = LINE.matcher(line.text());
                        if (match.matches()) {
                            scan.accept(pending);
                            Instant time = logInstant(match.group("time"));
                            if (time == null) { scan.malformed++; pending = null; }
                            else pending = new Record(match, time, file.getFileName().toString(), line.clipped());
                        } else if (line.text().matches("^\\d{4}-\\d{2}-\\d{2}T.*")) {
                            scan.accept(pending);
                            pending = null;
                            scan.malformed++;
                        } else if (pending != null && isStackLine(line.text())) {
                            pending.appendStack(line.text(), line.clipped());
                        }
                    }
                    scan.accept(pending);
                    if (scan.lines >= props.getMaxLines()) scan.warn("达到总行数上限，停止扫描");
                }
            } catch (IOException | SecurityException e) {
                scan.warn("部分日志文件读取失败；核查目录权限或文件轮转");
                log.warn("event=logdiag.read.failed exceptionType={}", e.getClass().getSimpleName());
            }
            if (budget.exhausted) break;
        }
        if (budget.exhausted) scan.warn("达到总字节上限，停止扫描");
        if (scan.malformed > 0) scan.warn("部分日志头格式或时间损坏，已忽略；请核查原文件");
        List<LogDiagDto.Counter> top = new ArrayList<>(scan.events.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Count>>comparingInt(e -> e.getValue().total).reversed()
                        .thenComparing(Map.Entry::getKey))
                .limit(20).map(e -> new LogDiagDto.Counter(e.getKey(), e.getValue().total, e.getValue().sample)).toList());
        // 命中 PLAYBOOK 的低频事件（如 audit.write.dropped）不因 top20 截断而丢失：补在榜尾，保证外发摘要仍可见。
        scan.events.entrySet().stream()
                .filter(e -> e.getKey().startsWith("event=") && PLAYBOOK.containsKey(e.getKey().substring(6)))
                .filter(e -> top.stream().noneMatch(c -> c.key().equals(e.getKey())))
                .sorted(Comparator.<Map.Entry<String, Count>>comparingInt(e -> e.getValue().total).reversed()
                        .thenComparing(Map.Entry::getKey))
                .forEach(e -> top.add(new LogDiagDto.Counter(e.getKey(), e.getValue().total, e.getValue().sample)));
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("matchedEntries", scan.matches);
        summary.put("returnedEntries", scan.entries.size());
        summary.put("errorEvents", scan.errors);
        summary.put("events", scan.events.size());
        summary.put("droppedAggregationKeys", scan.droppedKeys);
        summary.put("bytesScanned", budget.bytes);
        summary.put("malformedHeaders", scan.malformed);
        summary.put("traceIdFilter", filter.trace != null);
        summary.put("runIdFilter", filter.run != null);
        summary.put("sourcePolicy", "主日志优先；无主日志时使用 ERROR 文件，避免副本重复计数");
        return new LogDiagDto.Result(UUID.randomUUID().toString(), scan.files, scan.lines, scan.truncated,
                Map.copyOf(summary), List.copyOf(scan.entries), List.copyOf(top), findings(scan), List.copyOf(scan.warnings));
    }

    /** 仅外发服务端生成的计数和静态运维建议；不转发日志消息、堆栈、用户输入或未知 event token。 */
    public String renderSummary(LogDiagDto.Result result) {
        StringBuilder out = new StringBuilder("## 日志诊断摘要\n");
        out.append("- scanId: ").append(result.scanId()).append('\n');
        out.append("- 扫描: ").append(result.filesScanned()).append(" 文件 / ").append(result.linesScanned()).append(" 行\n");
        out.append("- 匹配: ").append(result.summary().getOrDefault("matchedEntries", 0)).append(" 条；错误/失败事件: ")
                .append(result.summary().getOrDefault("errorEvents", 0)).append('\n');
        if (result.truncated()) out.append("- 结果不完整，请缩小时间窗或在内网查看详细证据\n");
        result.topErrors().stream().filter(c -> c.key().startsWith("event=") && PLAYBOOK.containsKey(c.key().substring(6)))
                .limit(5).forEach(c -> {
                    String[] rule = PLAYBOOK.get(c.key().substring(6));
                    out.append("- ").append(rule[0]).append(" × ").append(c.count()).append(": ").append(rule[1]).append('\n');
                });
        out.append("- 具体堆栈、源文件位置与请求标识请在内网诊断结果查看\n");
        return out.toString();
    }

    private List<LogDiagDto.Finding> findings(Scan scan) {
        List<LogDiagDto.Finding> findings = new ArrayList<>();
        // 直接检查完整的有界聚合，重要的低频故障不会被 top20 中的成功事件淹没。
        PLAYBOOK.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(rule -> {
            Count count = scan.events.get("event=" + rule.getKey());
            if (count != null) findings.add(new LogDiagDto.Finding(rule.getKey().endsWith(".completed") ? "info" : "warning",
                    rule.getValue()[0], "event=" + rule.getKey() + " 出现 " + count.total + " 次", rule.getValue()[1]));
        });
        scan.entries.stream().filter(e -> e.exception() != null).limit(4).forEach(e -> {
            LogDiagDto.ExceptionDetail detail = e.exception();
            findings.add(new LogDiagDto.Finding("error", "异常根因类型：" + detail.rootCauseType(),
                    e.sourceFile() + " " + e.time() + " traceId=" + e.traceId() + " location=" + detail.location(),
                    "先核查 rootCauseType 对应依赖，再检查 location 指向的项目源码；stackTrace 为有界原始证据，修复后重放验证"));
        });
        if (scan.filter.trace != null && scan.matches == 0) findings.add(new LogDiagDto.Finding("info", "该 traceId 未命中",
                scan.truncated ? "扫描被截断，不能据此判定无日志" : "本次所选日志未找到该 traceId",
                "确认实例、时间窗和日志目录；优先使用响应 X-Trace-Id，OTel trace 可能覆盖请求头"));
        return List.copyOf(findings);
    }

    private final class Scan {
        final Filter filter;
        final Map<String, Count> events = new LinkedHashMap<>();
        final List<LogDiagDto.Entry> entries = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
        long lines, matches, errors, droppedKeys, malformed;
        int files;
        boolean truncated;
        Scan(Filter filter) { this.filter = filter; }
        void warn(String message) { truncated = true; if (!warnings.contains(message)) warnings.add(message); }
        void count(String key, String sample) {
            Count count = events.get(key);
            if (count == null) {
                if (events.size() >= MAX_KEYS) { droppedKeys++; warn(KEY_LIMIT); return; }
                count = new Count(sample);
                events.put(key, count);
            }
            count.total++;
        }
        void accept(Record record) {
            if (record == null) return;
            if (record.stackTruncated) warn("异常堆栈达到证据上限；详细原因请查原文件");
            if (!filter.matches(record)) return;
            matches++;
            if (entries.size() < filter.limit) entries.add(record.entry());
            else warn("匹配条目超过返回上限；聚合仍继续，建议缩小时间窗");
            Matcher event = EVENT.matcher(record.message);
            if (event.find()) {
                String name = event.group(1);
                count("event=" + name, record.message);
                if (!"ERROR".equals(record.level) && (name.contains("failed") || name.contains("dropped"))) errors++;
            }
            if ("ERROR".equals(record.level)) errors++;
            if (!record.type.isEmpty()) count("throwable=" + record.type, record.message);
            if (!record.rootType.isEmpty() && !record.type.equals(record.rootType)) count("throwable=" + record.rootType, record.message);
        }
    }

    private static final class Count {
        final String sample;
        int total;
        Count(String sample) { this.sample = sample; }
    }

    private static final class Filter {
        final String trace, run, task, level, needle;
        final Instant start, end;
        final int limit;
        Filter(LogDiagDto.Query query, int maxResults) {
            trace = blankToNull(query.traceId()); run = blankToNull(query.runId()); task = blankToNull(query.task());
            String requestedLevel = blankToNull(query.level());
            level = requestedLevel == null ? null : requestedLevel.toUpperCase(Locale.ROOT);
            if (level != null && !LEVELS.contains(level)) throw new BusinessException(400, "level 须为 TRACE/DEBUG/INFO/WARN/ERROR");
            String contains = blankToNull(query.contains());
            needle = contains == null ? null : contains.toLowerCase(Locale.ROOT);
            start = parseInstant(query.start()); end = parseInstant(query.end());
            if (start != null && end != null && start.isAfter(end)) throw new BusinessException(400, "start 不得晚于 end");
            if (query.limit() < 0 || query.limit() > 1000) throw new BusinessException(400, "limit 须在 0..1000");
            limit = query.limit() == 0 ? maxResults : Math.min(query.limit(), maxResults);
        }
        boolean matches(Record record) {
            if (start != null && record.instant.isBefore(start) || end != null && record.instant.isAfter(end)) return false;
            if (trace != null && !trace.equals(record.trace) || run != null && !run.equals(record.run)
                    || task != null && !task.equals(record.task) || level != null && !level.equals(record.level)) return false;
            return needle == null || record.message.toLowerCase(Locale.ROOT).contains(needle)
                    || record.stack.stream().anyMatch(s -> s.toLowerCase(Locale.ROOT).contains(needle));
        }
    }

    private static final class Record {
        final String time, level, logger, thread, trace, run, task, tenant, user, method, path, message, source;
        final Instant instant;
        final List<String> stack = new ArrayList<>();
        String type = "", rootType = "", location = "";
        int stackChars;
        boolean stackTruncated;
        Record(Matcher m, Instant instant, String source, boolean clipped) {
            time = m.group("time"); level = m.group("level").trim(); logger = m.group("logger");
            thread = m.group("thread"); trace = clean(m.group("trace")); run = clean(m.group("run")); task = clean(m.group("task"));
            tenant = clean(m.group("tenant")); user = clean(m.group("user")); method = clean(m.group("method")); path = clean(m.group("path"));
            message = m.group("msg"); this.source = source; this.instant = instant;
            stackTruncated = clipped;
            detectException(message);
        }
        void appendStack(String line, boolean clipped) {
            detectException(line);
            if (clipped) stackTruncated = true;
            int room = MAX_STACK_CHARS - stackChars;
            if (stack.size() >= MAX_STACK_LINES || room <= 0) { stackTruncated = true; return; }
            if (line.length() > room) { line = line.substring(0, room); stackTruncated = true; }
            stack.add(line); stackChars += line.length();
        }
        void detectException(String line) {
            Matcher throwable = THROWABLE.matcher(line);
            if (throwable.find()) {
                String found = throwable.group(1);
                if (found.length() <= 256) {
                    if (type.isEmpty()) { type = found; rootType = found; }
                    if (line.stripLeading().startsWith("Caused by:")) rootType = found;
                }
            }
            if (location.isEmpty()) {
                Matcher frame = LOCATION.matcher(line);
                if (frame.find()) location = frame.group(1);
            }
        }
        LogDiagDto.Entry entry() {
            LogDiagDto.ExceptionDetail detail = type.isEmpty() && stack.isEmpty() ? null
                    : new LogDiagDto.ExceptionDetail(type, rootType, location, List.copyOf(stack), stackTruncated);
            return new LogDiagDto.Entry(time, level, logger, thread, trace, run, task, tenant, user, method, path, message, source, detail);
        }
    }

    private List<Path> candidateFiles(List<String> warnings) {
        Path base = props.getDirectory().toAbsolutePath().normalize();
        if (!Files.isDirectory(base)) { warnings.add("日志目录不存在；本次没有可扫描的文件"); return List.of(); }
        try {
            Path realBase = base.toRealPath();
            List<Path> files;
            try (Stream<Path> paths = Files.list(realBase)) {
                files = paths.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                        .filter(p -> props.getFilePatterns().stream().anyMatch(pattern -> !pattern.contains("/") && !pattern.contains("\\")
                                && matchesGlob(p.getFileName().toString(), pattern)))
                        .filter(p -> {
                            try { return p.toRealPath().startsWith(realBase); }
                            catch (IOException e) { return false; }
                        }).limit(MAX_FILES + 1L).collect(java.util.stream.Collectors.toCollection(ArrayList::new));
            }
            if (files.size() > MAX_FILES) { warnings.add("日志文件数量达到上限，部分文件未扫描"); files.remove(files.size() - 1); }
            boolean hasMain = files.stream().anyMatch(p -> !isErrorCopy(p));
            if (hasMain) files.removeIf(LogDiagService::isErrorCopy);
            files.sort(Comparator.<Path>comparingInt(p -> p.getFileName().toString().equals("energy-ems.log") ? 0 : 1)
                    .thenComparing(Comparator.comparingLong(LogDiagService::modified).reversed()).thenComparing(Path::toString));
            return files;
        } catch (IOException | SecurityException e) {
            warnings.add("日志目录读取失败；核查目录配置与权限");
            return List.of();
        }
    }

    private static boolean isErrorCopy(Path path) { return path.getFileName().toString().startsWith("energy-ems-error."); }
    private static long modified(Path path) { try { return Files.getLastModifiedTime(path).toMillis(); } catch (IOException e) { return 0; } }
    private static boolean isStackLine(String line) {
        String s = line.stripLeading();
        return s.startsWith("at ") || s.startsWith("Caused by:") || s.startsWith("Suppressed:")
                || s.startsWith("... ") || THROWABLE.matcher(s).lookingAt();
    }

    /** 字面文件名 glob，只有 '*' 与 '?' 有通配含义。 */
    public static boolean matchesGlob(String name, String pattern) {
        int ni = 0, pi = 0, star = -1, mark = 0;
        while (ni < name.length()) {
            if (pi < pattern.length() && (pattern.charAt(pi) == '?' || pattern.charAt(pi) == name.charAt(ni))) { ni++; pi++; }
            else if (pi < pattern.length() && pattern.charAt(pi) == '*') { star = pi++; mark = ni; }
            else if (star >= 0) { pi = star + 1; ni = ++mark; }
            else return false;
        }
        while (pi < pattern.length() && pattern.charAt(pi) == '*') pi++;
        return pi == pattern.length();
    }

    private static Instant logInstant(String value) { try { return Instant.parse(value); } catch (DateTimeParseException e) { return null; } }
    private static Instant parseInstant(String value) {
        String s = blankToNull(value);
        if (s == null) return null;
        Instant parsed = logInstant(s);
        if (parsed == null) throw new BusinessException(400, "时间格式须为 ISO-8601，如 2026-11-18T09:00:00+08:00");
        return parsed;
    }
    private static String clean(String value) { return value == null || value.isBlank() || "N/A".equals(value.trim()) ? "" : value.trim(); }
    private static String blankToNull(String value) { return value == null || value.isBlank() ? null : value.trim(); }
}
