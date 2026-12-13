package com.energy.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.common.observability.BusinessMetrics;
import com.energy.device.dto.CommandAck;
import com.energy.device.dto.CommandFrame;
import com.energy.device.dto.CommandLogView;
import com.energy.device.dto.CommandRequest;
import com.energy.device.entity.DeviceCommandLog;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceCommandLogMapper;
import io.micrometer.observation.annotation.Observed;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 远程下发命令服务：校验设备在线 → 经协议层编码 → 写日志 → 通过 MQTT 真实下发，
 * 并处理设备 ACK 回执（G2-A 闭环，仅 MQTT JSON 设备）。
 *
 * <p>下行报文由 {@link CommandEncoder} 按设备协议编码（协议内核实现
 * ProtocolRegistryEncoder 适配 ProtocolRegistry，M2.1：MQTT 设备发 JSON、
 * Modbus 设备发带 CRC 的二进制帧），投递由 {@link CommandTransmitter} 完成
 * （MQTT 实现 MqttCommandTransmitter）。device 域不直接依赖协议内核与传输实现
 * （依赖反转消解 device→iot 环）。</p>
 *
 * <p><b>ACK 闭环不变量（G2-A 契约）</b>：服务端生成一次 requestId
 * （小写hex 16..32），编码与日志持久化共用同一 ID；命令日志先以
 * pending + requestId + targetSn + deadlineTime 提交，随后才 MQTT 发布——
 * 日志先提交再允许设备响应，快 ACK 不会查不到记录。发布成功只条件写
 * sent_time；发布失败条件置 failed（PUBLISH_FAILED/GATEWAY_UNAVAILABLE）。
 * ACK 按 topicSN + 持久化 targetSn + 日志 deviceId 三路匹配 requestId，
 * 不按「最近 pending」猜测；未知 requestId 只诊断不创建日志。终态转移只在
 * {@code WHERE result='pending'} 条件下发生，与 5 秒超时扫描互斥：
 * 相同终态 ACK 幂等，冲突/迟到 ACK 只计诊断不改终态，且无自动重新下发。</p>
 */
@Slf4j
@Service
public class DeviceCommandService {

    /** 设备回执不可使用的平台保留错误码（伪造即拒绝整条 ACK） */
    private static final Set<String> RESERVED_ERROR_CODES =
            Set.of("PUBLISH_FAILED", "ACK_TIMEOUT", "GATEWAY_UNAVAILABLE");

    /** 设备侧错误码契约：[A-Z0-9_]{1,64} */
    private static final Pattern ERROR_CODE_PATTERN = Pattern.compile("[A-Z0-9_]{1,64}");

    /** errorMessage 长度上限（超出拒绝整条 ACK） */
    private static final int ERROR_MESSAGE_MAX_LEN = 256;

    private final DeviceCommandLogMapper commandLogMapper;
    private final DeviceInstanceService deviceInstanceService;
    private final CommandEncoder commandEncoder;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;
    private final BusinessMetrics metrics;

    /** 默认回执超时（毫秒）；请求缺省 timeoutMs 时生效，不改共享 YAML，环境变量可覆盖 */
    @Value("${energy.command.ack-timeout-default-ms:30000}")
    private int defaultTimeoutMs;

    /** 超时扫描开关（隔离测试关闭，手工驱动 scanTimeoutCommands 保持确定性） */
    @Value("${energy.command.ack-timeout-scan-enabled:true}")
    private boolean scanEnabled;

    @Autowired(required = false)
    private CommandTransmitter commandTransmitter;

    /** 安全联锁守卫（enterprise 域提供实现；未装配时不做联锁判定，保持既有行为） */
    @Autowired(required = false)
    private CommandGuard commandGuard;

    public DeviceCommandService(DeviceCommandLogMapper commandLogMapper,
                                DeviceInstanceService deviceInstanceService,
                                CommandEncoder commandEncoder,
                                com.fasterxml.jackson.databind.ObjectMapper objectMapper,
                                BusinessMetrics metrics) {
        this.commandLogMapper = commandLogMapper;
        this.deviceInstanceService = deviceInstanceService;
        this.commandEncoder = commandEncoder;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
    }

    /**
     * 下发命令：校验设备在线 → 协议编码（与日志共用 requestId）→ 日志先提交
     * （pending + requestId + targetSn + deadline）→ MQTT 发布，成功只写 sent_time，
     * 失败条件置 failed 保留发送失败记录。
     *
     * @param deviceId 设备ID
     * @param req      命令请求（timeoutMs 可选，缺省 {@code defaultTimeoutMs}）
     * @return 落库后的日志ID
     */
    @Observed(name = "energy.command.send")
    public Long sendCommand(Long deviceId, CommandRequest req) {
        DeviceInstance device = deviceInstanceService.getById(deviceId);
        if (!"online".equals(device.getStatus())) {
            metrics.commandSent("rejected");
            throw new BusinessException("设备当前不在线，禁止下发: " + device.getStatus());
        }

        // 安全联锁门禁：领域模型中配置的联锁条件不满足时拒绝下发（不写命令日志）
        if (commandGuard != null && device.getSiteId() != null) {
            Map<String, Object> context = new java.util.HashMap<>();
            context.put("deviceId", deviceId);
            context.put("sn", device.getSn());
            context.put("status", device.getStatus());
            context.put("productId", device.getProductId());
            context.put("functionCode", req.getFunctionCode());
            commandGuard.requireAllowed(device.getSiteId(), deviceId, context);
        }

        int timeoutMs = req.getTimeoutMs() != null ? req.getTimeoutMs() : defaultTimeoutMs;

        // 服务端生成一次 requestId（小写hex 16 位，契约 16..32）：编码/日志/超时/回执共用
        String requestId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);

        // 协议层编码（失败即抛，未落日志）；Modbus 设备在此获得合法 CRC 帧
        byte[] payload = commandEncoder.encode(device.getProtocol(),
                new CommandFrame(device.getSn(), req.getFunctionCode(),
                        parseParams(req.getParams()), requestId, device.getProductId()));

        // 先持久化 pending + requestId + targetSn + deadline（insert 自动提交先于发布，
        // 设备快 ACK 到达时记录必然可见；targetSn 快照防发后改 SN 串回执）
        LocalDateTime now = LocalDateTime.now();
        DeviceCommandLog cmdLog = new DeviceCommandLog();
        cmdLog.setDeviceId(deviceId);
        cmdLog.setTenantId(device.getTenantId());
        cmdLog.setFunctionCode(req.getFunctionCode());
        cmdLog.setParams(req.getParams());
        cmdLog.setResult("pending");
        cmdLog.setRequestId(requestId);
        cmdLog.setTargetSn(device.getSn());
        cmdLog.setDeadlineTime(now.plus(Duration.ofMillis(timeoutMs)));
        cmdLog.setOperatorId(com.energy.common.context.TenantContext.getUserId());
        commandLogMapper.insert(cmdLog);
        Long logId = cmdLog.getId();

        if (commandTransmitter != null) {
            try {
                commandTransmitter.sendEncoded(device.getSn(), payload);
                metrics.commandSent("success");
                markSent(logId);
            } catch (Exception e) {
                log.error("mqtt publish command failed, deviceId={}, logId={}", deviceId, logId, e);
                metrics.commandSent("failed");
                markPublishFailed(logId, "PUBLISH_FAILED", "MQTT 发布失败，命令未送达");
            }
        } else {
            log.warn("mqtt gateway not available, command only logged, deviceId={}, logId={}",
                    deviceId, logId);
            metrics.commandSent("failed");
            markPublishFailed(logId, "GATEWAY_UNAVAILABLE", "MQTT 网关不可用，命令未下发");
        }
        return logId;
    }

    /**
     * 处理设备 ACK（{@code energy/{sn}/command/ack}，由 iot 域 CommandAckInboundHandler 调入）：
     * 校验字段契约 → 按 requestId 定位日志 → topicSN/持久化 targetSn/日志 deviceId 三路核对 →
     * {@code WHERE result='pending'} 条件终态更新。任何非法/未知/SN 不一致的 ACK 只写诊断日志，
     * 不创建日志、不改状态。
     *
     * @param topicSn topic energy/{sn}/command/ack 的 SN 段
     * @param ack     payload 解析结果（可为 null/缺字段，一律拒绝）
     */
    public void processCommandAck(String topicSn, CommandAck ack) {
        if (isBlank(topicSn) || ack == null) {
            log.warn("command ack rejected: blank topic sn or null payload, sn={}", topicSn);
            return;
        }
        // 1) 字段契约：requestId 必填；status 仅 success/failed；payload.sn 出现须等于 topicSN
        if (isBlank(ack.requestId())) {
            log.warn("command ack rejected: missing requestId, sn={}", topicSn);
            return;
        }
        boolean success = "success".equals(ack.status());
        boolean failed = "failed".equals(ack.status());
        if (!success && !failed) {
            log.warn("command ack rejected: illegal status={}, requestId={}, sn={}",
                    ack.status(), ack.requestId(), topicSn);
            return;
        }
        if (ack.sn() != null && !topicSn.equals(ack.sn())) {
            log.warn("command ack rejected: payload sn={} mismatches topic sn={}",
                    ack.sn(), topicSn);
            return;
        }
        String errorCode = null;
        String errorMessage = null;
        if (failed) {
            errorCode = isBlank(ack.errorCode()) ? "DEVICE_ERROR" : ack.errorCode();
            if (!ERROR_CODE_PATTERN.matcher(errorCode).matches()) {
                log.warn("command ack rejected: illegal errorCode={}, requestId={}, sn={}",
                        errorCode, ack.requestId(), topicSn);
                return;
            }
            if (RESERVED_ERROR_CODES.contains(errorCode)) {
                log.warn("command ack rejected: device forged reserved code {}, requestId={}, sn={}",
                        errorCode, ack.requestId(), topicSn);
                return;
            }
            if (ack.errorMessage() != null && ack.errorMessage().length() > ERROR_MESSAGE_MAX_LEN) {
                log.warn("command ack rejected: errorMessage over {} chars, requestId={}, sn={}",
                        ERROR_MESSAGE_MAX_LEN, ack.requestId(), topicSn);
                return;
            }
            errorMessage = ack.errorMessage();
        }

        // 2) 按 requestId 定位日志；未知 requestId 只诊断，不新建日志
        DeviceCommandLog target = commandLogMapper.selectOne(new LambdaQueryWrapper<DeviceCommandLog>()
                .eq(DeviceCommandLog::getRequestId, ack.requestId()).last("LIMIT 1"));
        if (target == null) {
            log.warn("command ack unknown requestId={}, sn={}", ack.requestId(), topicSn);
            return;
        }
        // 3) SN 归属三路核对：持久化 targetSn 快照 + topicSN + 该 SN 的设备ID与日志 deviceId
        if (isBlank(target.getTargetSn()) || !target.getTargetSn().equals(topicSn)) {
            log.warn("command ack rejected: sn mismatch topic={}, targetSn={}, requestId={}",
                    topicSn, target.getTargetSn(), ack.requestId());
            return;
        }
        DeviceInstance device = deviceInstanceService.getBySn(topicSn);
        if (device == null || !device.getId().equals(target.getDeviceId())) {
            log.warn("command ack rejected: device mismatch sn={}, logDeviceId={}, requestId={}",
                    topicSn, target.getDeviceId(), ack.requestId());
            return;
        }

        // 4) 条件终态更新：仅 pending 可终结，与超时扫描互斥（同条件竞争只有一个赢家）
        int updated = commandLogMapper.update(null, new LambdaUpdateWrapper<DeviceCommandLog>()
                .eq(DeviceCommandLog::getId, target.getId())
                .eq(DeviceCommandLog::getResult, "pending")
                .set(DeviceCommandLog::getResult, ack.status())
                .set(DeviceCommandLog::getAckTime, LocalDateTime.now())
                .set(failed, DeviceCommandLog::getErrorCode, errorCode)
                .set(failed, DeviceCommandLog::getErrorMessage, errorMessage));
        if (updated == 1) {
            log.info("command ack applied: logId={}, requestId={}, result={}",
                    target.getId(), ack.requestId(), ack.status());
            return;
        }
        // 5) 已终态：相同终态 ACK 幂等（重复回执）；冲突/迟到终态只计诊断，不改写
        DeviceCommandLog current = commandLogMapper.selectById(target.getId());
        if (current != null && current.getResult().equals(ack.status())) {
            log.info("command ack duplicate (idempotent no-op): logId={}, result={}",
                    target.getId(), ack.status());
        } else {
            log.warn("command ack conflict/late, terminal state kept: logId={}, current={}, incoming={}",
                    target.getId(),
                    current == null ? "gone" : current.getResult(), ack.status());
        }
    }

    /**
     * 查询单条下发命令的执行结果。
     *
     * <p>守卫：设备存在且当前租户/站点可见（经 {@code deviceInstanceService.getById}
     * 站点守卫）；日志属于该路径设备且租户归属一致，不一致一律 404，不泄露他租户日志。
     * 历史无 requestId 的 pending 行原样返回「结果未知」，不做批量改写。</p>
     *
     * @param deviceId   路径设备ID
     * @param commandId 命令日志ID
     * @return 结果视图
     */
    public CommandLogView queryCommand(Long deviceId, Long commandId) {
        DeviceInstance device = deviceInstanceService.getById(deviceId);
        DeviceCommandLog cmd = commandLogMapper.selectById(commandId);
        if (cmd == null || !deviceId.equals(cmd.getDeviceId())
                || !device.getTenantId().equals(cmd.getTenantId())) {
            throw new BusinessException(404, "命令日志不存在: " + commandId);
        }
        CommandLogView view = new CommandLogView();
        view.setId(cmd.getId());
        view.setDeviceId(cmd.getDeviceId());
        view.setFunctionCode(cmd.getFunctionCode());
        view.setRequestId(cmd.getRequestId());
        view.setResult(cmd.getResult());
        view.setSentTime(cmd.getSentTime());
        view.setDeadlineTime(cmd.getDeadlineTime());
        view.setAckTime(cmd.getAckTime());
        view.setErrorCode(cmd.getErrorCode());
        view.setErrorMessage(cmd.getErrorMessage());
        return view;
    }

    /**
     * ACK 超时扫描：每 5 秒将 {@code pending 且 request_id 非空 且 deadline_time < now}
     * 的命令条件更新为 failed(ACK_TIMEOUT)。多实例并发由 WHERE 条件互斥
     * （只有一个实例赢得条件更新），最晚在 deadline 后 5 秒转入终态；
     * 旧 pending（request_id 为 NULL）不参与；不做自动重新下发。
     */
    @Scheduled(fixedRate = 5000)
    public void scanTimeoutCommands() {
        if (!scanEnabled) {
            return;
        }
        int marked = commandLogMapper.update(null, new LambdaUpdateWrapper<DeviceCommandLog>()
                .eq(DeviceCommandLog::getResult, "pending")
                .isNotNull(DeviceCommandLog::getRequestId)
                .lt(DeviceCommandLog::getDeadlineTime, LocalDateTime.now())
                .set(DeviceCommandLog::getResult, "failed")
                .set(DeviceCommandLog::getErrorCode, "ACK_TIMEOUT")
                .set(DeviceCommandLog::getErrorMessage, "设备 ACK 超时，不重新下发"));
        if (marked > 0) {
            log.info("command ack timeout scan: marked {} commands failed(ACK_TIMEOUT)", marked);
        }
    }

    /** 发布成功：条件写 sent_time（设备快 ACK 已终态时 WHERE pending 失配，安全空转） */
    private void markSent(Long logId) {
        commandLogMapper.update(null, new LambdaUpdateWrapper<DeviceCommandLog>()
                .eq(DeviceCommandLog::getId, logId)
                .eq(DeviceCommandLog::getResult, "pending")
                .set(DeviceCommandLog::getSentTime, LocalDateTime.now()));
    }

    /** 发布不可达/失败：条件置 failed 保留记录（避免永久 pending 让运维误判），细因写 errorCode */
    private void markPublishFailed(Long logId, String errorCode, String errorMessage) {
        commandLogMapper.update(null, new LambdaUpdateWrapper<DeviceCommandLog>()
                .eq(DeviceCommandLog::getId, logId)
                .eq(DeviceCommandLog::getResult, "pending")
                .set(DeviceCommandLog::getResult, "failed")
                .set(DeviceCommandLog::getErrorCode, errorCode)
                .set(DeviceCommandLog::getErrorMessage, errorMessage));
    }

    /** 参数 JSON 字符串 → Map；空串/null 视为无参，非法 JSON 直接拒绝（防下发半截参数） */
    private Map<String, Object> parseParams(String params) {
        if (params == null || params.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(params,
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {
                    });
        } catch (Exception e) {
            throw new BusinessException("命令参数必须是 JSON 对象: " + e.getMessage());
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
