package com.energy.iot.auth;

import com.energy.common.spi.DeviceKeyVerifier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * EMQX 5 HTTP 认证/授权回调的判定逻辑。
 *
 * <p>为什么放在平台侧：MQTT 入站消息只带 topic 与 payload，应用拿不到发布者的连接身份，
 * 「设备只能以自己的 SN 发布」只能由 broker 在连接与发布时把关（见 MqttConfig 说明）。
 * 这里提供 broker 回调所需的两个判定：</p>
 * <ul>
 *   <li>认证：username=设备 SN、password=设备 API-Key，Key 有效且归属该 SN 才放行；
 *       平台自身订阅连接（mqtt.username/password）以超级用户放行。</li>
 *   <li>授权：设备可发布自身 SN 的 {@code telemetry} 和 {@code command/ack}，
 *       可订阅自身 SN 的 {@code command}。其余主题拒绝。</li>
 * </ul>
 */
@Slf4j
@Service
public class EmqxAuthService {

    /** 认证/授权判定结果，取值与 EMQX 5 HTTP 回调协议一致 */
    public enum Decision { ALLOW, DENY }

    /** 认证结果：是否放行 + 是否超级用户（超级用户在 EMQX 侧跳过授权检查） */
    public record AuthnResult(Decision decision, boolean superuser) {
        static AuthnResult deny() {
            return new AuthnResult(Decision.DENY, false);
        }
    }

    private static final String TOPIC_PREFIX = "energy/";

    private final DeviceKeyVerifier keyVerifier;
    private final String platformUsername;
    private final String platformPassword;

    public EmqxAuthService(DeviceKeyVerifier keyVerifier,
                           @Value("${mqtt.username:}") String platformUsername,
                           @Value("${mqtt.password:}") String platformPassword) {
        this.keyVerifier = keyVerifier;
        this.platformUsername = platformUsername;
        this.platformPassword = platformPassword;
    }

    /**
     * 连接认证。
     *
     * @param username 连接用户名（设备 SN / 平台账号）
     * @param password 连接密码（设备 API-Key / 平台口令）
     * @return 判定结果
     */
    public AuthnResult authenticate(String username, String password) {
        if (isBlank(username) || isBlank(password)) {
            return AuthnResult.deny();
        }
        if (isPlatform(username)) {
            boolean ok = constantTimeEquals(password, platformPassword);
            if (!ok) {
                log.warn("emqx authn: 平台账号口令错误, username={}", username);
            }
            return ok ? new AuthnResult(Decision.ALLOW, true) : AuthnResult.deny();
        }
        if (!isValidSn(username)) {
            return AuthnResult.deny();
        }
        boolean ok = keyVerifier.verifyForSn(password, username);
        if (!ok) {
            // 不记录 password，避免 Key 落日志
            log.warn("emqx authn: 设备 Key 无效或不属于该 SN, sn={}", username);
        }
        return ok ? new AuthnResult(Decision.ALLOW, false) : AuthnResult.deny();
    }

    /**
     * 发布/订阅授权。
     *
     * @param username 连接用户名（已通过认证）
     * @param topic    目标 topic
     * @param action   publish / subscribe
     * @return 判定结果
     */
    public Decision authorize(String username, String topic, String action) {
        if (isBlank(username) || isBlank(topic) || isBlank(action)) {
            return Decision.DENY;
        }
        if (isPlatform(username)) {
            return Decision.ALLOW;
        }
        if (!isValidSn(username)) {
            return Decision.DENY;
        }
        // 精确匹配：通配符订阅（energy/+/command、#）不等于自身 topic，自然被拒
        String prefix = TOPIC_PREFIX + username;
        boolean allowed = switch (action) {
            case "publish" -> topic.equals(prefix + "/telemetry") || topic.equals(prefix + "/command/ack");
            case "subscribe" -> topic.equals(prefix + "/command");
            default -> false;
        };
        return allowed ? Decision.ALLOW : Decision.DENY;
    }

    /** 平台账号仅在配置了用户名与口令时生效：两者有一为空则不存在平台账号，防空口令放行 */
    private boolean isPlatform(String username) {
        return !isBlank(platformUsername) && !isBlank(platformPassword) && platformUsername.equals(username);
    }

    /** SN 不得含 topic 分隔符与通配符，否则可借拼接越出自身 topic 命名空间 */
    private static boolean isValidSn(String sn) {
        return sn.indexOf('/') < 0 && sn.indexOf('+') < 0 && sn.indexOf('#') < 0;
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
