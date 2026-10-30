package com.energy.iot.auth;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.iot.auth.mapper.DeviceApiKeyMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.HexFormat;

/**
 * 设备 API-Key 服务（M2.4）：签发（明文只返回一次）/ 校验 / 吊销 / 轮换。
 *
 * <p>密钥形态 {@code ak_<32位随机>}，库中只存 SHA-256 哈希；
 * 校验走恒定时间比较之外的哈希查找（key_hash 唯一索引点查），
 * last_used_at 惰性更新。供 EMQX HTTP 认证回调与设备直连 HTTP 上报使用。</p>
 */
@Service
@RequiredArgsConstructor
public class DeviceApiKeyService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    private final DeviceApiKeyMapper apiKeyMapper;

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
     * 校验设备 Key（EMQX 认证回调 / 设备 HTTP 上报入口用）。
     *
     * @param plainKey 明文 Key
     * @return 命中的 Key 实体；无效返回 null
     */
    public DeviceApiKey verify(String plainKey) {
        if (plainKey == null || !plainKey.startsWith("ak_")) {
            return null;
        }
        DeviceApiKey key = apiKeyMapper.selectOne(
                new LambdaQueryWrapper<DeviceApiKey>()
                        .eq(DeviceApiKey::getKeyHash, sha256(plainKey))
                        .eq(DeviceApiKey::getStatus, "active"));
        if (key == null) {
            return null;
        }
        if (key.getExpireAt() != null && key.getExpireAt().isBefore(LocalDateTime.now())) {
            return null;
        }
        // 惰性刷使用时间（失败不阻断认证主流程）
        try {
            key.setLastUsedAt(LocalDateTime.now());
            apiKeyMapper.updateById(key);
        } catch (Exception ignored) {
            // 认证路径上不因审计字段失败而拒绝设备
        }
        return key;
    }

    /**
     * 吊销 Key。
     *
     * @param keyId KeyID
     */
    public void revoke(Long keyId) {
        DeviceApiKey key = apiKeyMapper.selectById(keyId);
        if (key == null) {
            throw new BusinessException("Key 不存在: " + keyId);
        }
        key.setStatus("revoked");
        key.setUpdateTime(LocalDateTime.now());
        apiKeyMapper.updateById(key);
    }

    /**
     * 轮换：签发新 Key + 吊销旧 Key（返回新明文）。
     *
     * @param keyId 旧 KeyID
     * @return 新明文 Key
     */
    public String rotate(Long keyId) {
        DeviceApiKey old = apiKeyMapper.selectById(keyId);
        if (old == null || !"active".equals(old.getStatus())) {
            throw new BusinessException("旧 Key 不存在或已吊销: " + keyId);
        }
        String plain = issue(old.getDeviceId(), old.getTenantId());
        revoke(keyId);
        return plain;
    }

    /**
     * 列设备的全部 Key（元数据，不含哈希）。
     *
     * @param deviceId 设备ID
     * @return Key 列表
     */
    public java.util.List<DeviceApiKey> listByDevice(Long deviceId) {
        return apiKeyMapper.selectList(
                new LambdaQueryWrapper<DeviceApiKey>()
                        .eq(DeviceApiKey::getDeviceId, deviceId)
                        .orderByDesc(DeviceApiKey::getCreateTime));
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
