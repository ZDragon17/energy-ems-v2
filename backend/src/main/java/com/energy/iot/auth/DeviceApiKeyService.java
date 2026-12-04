package com.energy.iot.auth;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.common.spi.DeviceKeyAdmin;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.iot.auth.mapper.DeviceApiKeyMapper;
import cn.dev33.satoken.context.SaHolder;
import cn.dev33.satoken.stp.StpUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;

/**
 * 设备 API-Key 服务（M2.4）：签发（明文只返回一次）/ 校验 / 吊销 / 轮换。
 *
 * <p>密钥形态 {@code ak_<32位随机>}，库中只存 SHA-256 哈希；
 * 校验走恒定时间比较之外的哈希查找（key_hash 唯一索引点查），
 * last_used_at 惰性更新。供 EMQX HTTP 认证回调与设备直连 HTTP 上报使用。</p>
 */
@Service
@RequiredArgsConstructor
public class DeviceApiKeyService implements com.energy.common.spi.DeviceKeyVerifier, DeviceKeyAdmin {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
    private static final long LAST_USED_INTERVAL_MINUTES = 1;

    private final DeviceApiKeyMapper apiKeyMapper;
    private final DeviceInstanceMapper deviceInstanceMapper;

    /**
     * 为设备签发新 Key（每设备允许多把 active，轮换期新旧并存）。
     *
     * @param deviceId 设备ID
     * @return 明文 Key（仅此一次可见，调用方须立即交付设备侧）
     */
    public String issue(Long deviceId, Long tenantId) {
        StringBuilder sb = new StringBuilder("ak_");
        for (int i = 0; i < 32; i++) {
            sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        String plain = sb.toString();

        DeviceApiKey key = new DeviceApiKey();
        key.setDeviceId(deviceId);
        key.setTenantId(tenantId == null ? 1L : tenantId);
        key.setKeyHash(sha256(plain));
        key.setKeySuffix(plain.substring(plain.length() - 4));
        key.setStatus("active");
        key.setExpireAt(LocalDateTime.now().plusYears(2));
        apiKeyMapper.insert(key);
        return plain;
    }

    /**
     * 管理端签发入口：Key 归属租户取设备自身租户（此前误用操作人租户，
     * 跨租户管理员会给设备挂错租户的 Key）。
     *
     * @param deviceId 设备ID（先经 assertDeviceOwned 校验归属）
     * @return 明文 Key
     */
    public String issueForDevice(Long deviceId) {
        DeviceInstance device = deviceInstanceMapper.selectById(deviceId);
        if (device == null) {
            throw new BusinessException(404, "设备不存在: " + deviceId);
        }
        return issue(deviceId, device.getTenantId());
    }

    /**
     * 校验设备 Key（EMQX 认证回调 / 设备 HTTP 上报入口用）。
     *
     * @param plainKey 明文 Key
     * @return 命中的 Key 实体；无效返回 null
     */
    public DeviceApiKey verify(String plainKey) {
        if (plainKey == null || !plainKey.startsWith("ak_")) {
            return null;
        }
        return recordUse(apiKeyMapper.selectOne(new LambdaQueryWrapper<DeviceApiKey>()
                .eq(DeviceApiKey::getKeyHash, sha256(plainKey))
                .eq(DeviceApiKey::getStatus, "active")));
    }

    private DeviceApiKey recordUse(DeviceApiKey key) {
        LocalDateTime now = LocalDateTime.now();
        if (key == null || (key.getExpireAt() != null && key.getExpireAt().isBefore(now))) {
            return null;
        }
        LocalDateTime cutoff = now.minusMinutes(LAST_USED_INTERVAL_MINUTES);
        if (key.getLastUsedAt() == null || key.getLastUsedAt().isBefore(cutoff)) {
            try {
                if (apiKeyMapper.update(new LambdaUpdateWrapper<DeviceApiKey>()
                        .eq(DeviceApiKey::getId, key.getId())
                        .eq(DeviceApiKey::getStatus, "active")
                        .and(w -> w.isNull(DeviceApiKey::getLastUsedAt).or().lt(DeviceApiKey::getLastUsedAt, cutoff))
                        .set(DeviceApiKey::getLastUsedAt, now)) > 0) {
                    key.setLastUsedAt(now);
                }
            } catch (Exception ignored) {
                // 使用时间写入失败不影响已完成的认证。
            }
        }
        return key;
    }

    /**
     * HTTP 遥测直连口校验（DeviceKeyVerifier）：Key 有效且归属当前 SN——
     * 防"持 A 设备 Key 伪装 B 设备上报"。
     */
    @Override
    public boolean verifyForSn(String plainKey, String sn) {
        return plainKey != null && plainKey.startsWith("ak_") && sn != null
                && recordUse(apiKeyMapper.findActiveForSn(sha256(plainKey), sn)) != null;
    }

    /**
     * 吊销 Key（校验 Key 归属当前租户，SUPER_ADMIN 豁免）。
     *
     * @param keyId KeyID
     */
    public void revoke(Long keyId) {
        DeviceApiKey key = apiKeyMapper.selectById(keyId);
        if (key == null) {
            throw new BusinessException(404, "Key 不存在: " + keyId);
        }
        assertKeyAccess(key);
        revokeActive(new LambdaUpdateWrapper<DeviceApiKey>().eq(DeviceApiKey::getId, keyId));
    }

    /**
     * 轮换：签发新 Key + 吊销旧 Key（返回新明文）。
     *
     * @param keyId 旧 KeyID
     * @return 新明文 Key
     */
    @Transactional
    public String rotate(Long keyId) {
        DeviceApiKey old = apiKeyMapper.selectById(keyId);
        if (old == null || !"active".equals(old.getStatus())) {
            throw new BusinessException(404, "旧 Key 不存在或已吊销: " + keyId);
        }
        assertKeyAccess(old);
        if (revokeActive(new LambdaUpdateWrapper<DeviceApiKey>().eq(DeviceApiKey::getId, keyId)) == 0) {
            throw new BusinessException(404, "旧 Key 不存在或已吊销: " + keyId);
        }
        return issue(old.getDeviceId(), old.getTenantId());
    }

    /**
     * 签发前校验设备归属：防止跨租户对任意 deviceId 签发 Key（拿到明文即可伪造设备上报）。
     *
     * @param deviceId 设备ID
     */
    public void assertDeviceOwned(Long deviceId) {
        DeviceInstance device = deviceInstanceMapper.selectById(deviceId);
        if (device == null) {
            throw new BusinessException(404, "设备不存在: " + deviceId);
        }
        assertTenantOwns(device.getTenantId(), "设备 " + deviceId);
        TenantContext.assertSiteVisible(device.getSiteId());
    }

    private void assertKeyAccess(DeviceApiKey key) {
        assertTenantOwns(key.getTenantId(), "Key " + key.getId());
        if (TenantContext.getVisibleSiteIds() != null) {
            assertDeviceOwned(key.getDeviceId());
        }
    }

    /** 资源归属校验：非 SUPER_ADMIN 只能操作本租户资源（fail-closed：无登录态且无租户上下文即拒绝） */
    private void assertTenantOwns(Long ownerTenantId, String what) {
        if (SaHolder.getContext().isValid() && StpUtil.hasRole("SUPER_ADMIN")) {
            return;
        }
        Long current = TenantContext.getTenantId();
        if (current == null || !current.equals(ownerTenantId)) {
            throw new BusinessException(403, "无权操作非本租户的" + what);
        }
    }

    /**
     * 列设备的全部 Key（元数据，不含哈希）。
     *
     * @param deviceId 设备ID
     * @return Key 列表
     */
    public List<DeviceApiKey> listByDevice(Long deviceId) {
        DeviceInstance device = deviceInstanceMapper.selectById(deviceId);
        if (device == null) {
            throw new BusinessException(404, "设备不存在: " + deviceId);
        }
        assertTenantOwns(device.getTenantId(), "设备 " + deviceId);
        TenantContext.assertSiteVisible(device.getSiteId());
        return apiKeyMapper.selectList(
                new LambdaQueryWrapper<DeviceApiKey>()
                        .eq(DeviceApiKey::getDeviceId, deviceId)
                        .orderByDesc(DeviceApiKey::getCreateTime));
    }

    /**
     * 吊销某设备全部 active 密钥（SPI 实现，供 device.lifecycle 报废终态调用）。
     *
     * <p>不校验租户归属：吊销由设备归属校验（assertDeviceOwned）在控制器层前置完成，
     * 此处仅按 deviceId 收口，避免跨模块再引 iot→device 的鉴权逻辑。</p>
     *
     * @param deviceId 设备ID
     * @return 吊销的密钥数量
     */
    @Override
    public int revokeActiveKeysForDevice(Long deviceId) {
        return revokeActive(new LambdaUpdateWrapper<DeviceApiKey>().eq(DeviceApiKey::getDeviceId, deviceId));
    }

    private int revokeActive(LambdaUpdateWrapper<DeviceApiKey> scope) {
        return apiKeyMapper.update(scope.eq(DeviceApiKey::getStatus, "active")
                .set(DeviceApiKey::getStatus, "revoked")
                .set(DeviceApiKey::getUpdateTime, LocalDateTime.now()));
    }

    private String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
