package com.energy.iot.auth;

import com.energy.common.spi.DeviceKeyVerifier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.energy.iot.auth.EmqxAuthService.Decision.ALLOW;
import static com.energy.iot.auth.EmqxAuthService.Decision.DENY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link EmqxAuthService} 判定逻辑单元测试：设备 Key↔SN 绑定、平台账号、topic 精确授权。
 */
class EmqxAuthServiceTest {

    /** 桩：只有 SN-001 持 ak_good 才通过 */
    private static final DeviceKeyVerifier VERIFIER = (key, sn) -> "ak_good".equals(key) && "SN-001".equals(sn);

    private final EmqxAuthService service = new EmqxAuthService(VERIFIER, "energy-admin", "platform-pw");

    @Test
    @DisplayName("认证：Key 有效且归属该 SN 放行，非超级用户")
    void deviceWithOwnKeyAllowed() {
        EmqxAuthService.AuthnResult r = service.authenticate("SN-001", "ak_good");
        assertEquals(ALLOW, r.decision());
        assertFalse(r.superuser());
    }

    @Test
    @DisplayName("认证：持他机 Key、错误 Key、空凭据一律拒绝")
    void deviceWithWrongKeyDenied() {
        assertEquals(DENY, service.authenticate("SN-002", "ak_good").decision());
        assertEquals(DENY, service.authenticate("SN-001", "ak_bad").decision());
        assertEquals(DENY, service.authenticate("SN-001", "").decision());
        assertEquals(DENY, service.authenticate(null, "ak_good").decision());
    }

    @Test
    @DisplayName("认证：SN 含 topic 分隔符或通配符直接拒绝")
    void snWithTopicMetaCharsDenied() {
        DeviceKeyVerifier permissive = (key, sn) -> true;
        EmqxAuthService s = new EmqxAuthService(permissive, "energy-admin", "platform-pw");
        assertEquals(DENY, s.authenticate("a/b", "ak_x").decision());
        assertEquals(DENY, s.authenticate("+", "ak_x").decision());
        assertEquals(DENY, s.authenticate("#", "ak_x").decision());
    }

    @Test
    @DisplayName("认证：平台账号口令正确为超级用户，错误拒绝")
    void platformAccount() {
        EmqxAuthService.AuthnResult ok = service.authenticate("energy-admin", "platform-pw");
        assertEquals(ALLOW, ok.decision());
        assertTrue(ok.superuser());
        assertEquals(DENY, service.authenticate("energy-admin", "wrong").decision());
    }

    @Test
    @DisplayName("认证：未配置平台口令时不存在平台账号，空口令不能借平台用户名放行")
    void platformAccountDisabledWhenPasswordUnset() {
        EmqxAuthService s = new EmqxAuthService(VERIFIER, "energy-admin", "");
        assertEquals(DENY, s.authenticate("energy-admin", "anything").decision());
        assertEquals(DENY, s.authorize("energy-admin", "energy/SN-001/command", "publish"));
    }

    @Test
    @DisplayName("授权：设备的遥测发布和命令订阅限定在自身 SN")
    void deviceTopicScope() {
        assertEquals(ALLOW, service.authorize("SN-001", "energy/SN-001/telemetry", "publish"));
        assertEquals(ALLOW, service.authorize("SN-001", "energy/SN-001/command", "subscribe"));
        // 伪造他机 SN 上报
        assertEquals(DENY, service.authorize("SN-001", "energy/SN-002/telemetry", "publish"));
        // 向自己/他机下发命令、订阅自己的遥测
        assertEquals(DENY, service.authorize("SN-001", "energy/SN-001/command", "publish"));
        assertEquals(DENY, service.authorize("SN-001", "energy/SN-001/telemetry", "subscribe"));
        // 通配符订阅窃听他机命令
        assertEquals(DENY, service.authorize("SN-001", "energy/+/command", "subscribe"));
        assertEquals(DENY, service.authorize("SN-001", "#", "subscribe"));
        assertEquals(DENY, service.authorize("SN-001", "energy/SN-001/telemetry", "unknown"));
    }

    @Test
    void deviceCanPublishOnlyItsOwnCommandAck() {
        assertEquals(ALLOW, service.authorize("SN-001", "energy/SN-001/command/ack", "publish"));
        assertEquals(DENY, service.authorize("SN-001", "energy/SN-002/command/ack", "publish"));
        assertEquals(DENY, service.authorize("SN-001", "energy/SN-001/command/ack", "subscribe"));
    }

    @Test
    @DisplayName("授权：平台账号全放行")
    void platformTopicScope() {
        assertEquals(ALLOW, service.authorize("energy-admin", "energy/+/telemetry", "subscribe"));
        assertEquals(ALLOW, service.authorize("energy-admin", "energy/SN-001/command", "publish"));
    }
}
