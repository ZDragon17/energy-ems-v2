package com.energy.system.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.common.support.ClusterSignals;
import com.energy.system.entity.TenantModule;
import com.energy.system.mapper.TenantModuleMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模块授权服务：付费模块（premium）的激活码签发 / 激活 / 直接开通 / 吊销 / 状态查询。
 *
 * <p><b>激活码形态</b>：{@code EMSL1.<base64url(payload)>.<base64url(HMAC-SHA256(payload) 前 16 字节)>}，
 * payload 为 JSON {@code {"tenantId":7,"modules":["storage"],"expiry":"2027-12-31"}}（码绑定签发租户）。
 * 离线交付：admin 在平台台生成激活码交给客户，客户在「模块授权」页输入激活——
 * 无需在线 license 服务器。签名防伪造；secret 须在生产配置固定值
 * {@code energy.license.secret}（未配置=启动随机，重启后未激活的码作废，已激活的不受影响——激活即落库）。</p>
 *
 * <p><b>授权定位（如实声明）</b>：商业软保护——防误用、续费对账。私有化部署客户拿得到数据库，
 * 本机制不构成防破解安全边界。</p>
 */
@Slf4j
@Service
public class LicenseService {

    /** 激活码前缀（版本化，未来换格式升版本号） */
    static final String CODE_PREFIX = "EMSL1.";
    /** 有效期上限：一次授权最长 5 年（防误签超长） */
    private static final int MAX_EXPIRY_YEARS = 5;
    /** 单次签发模块数上限（复审 P3-4：controller 入参校验引用同一常量，防漂移） */
    public static final int MAX_MODULES = 20;
    /** 配置签名密钥的最小字符数（防弱口令离线爆破，复审 P2-7） */
    static final int MIN_SECRET_CHARS = 32;


    private final TenantModuleMapper mapper;
    private final ClusterSignals clusterSignals;
    private final ObjectMapper objectMapper;
    /** 签名密钥：yml 配置固定值（生产），未配置则启动随机（dev；重启后未激活码作废） */
    private final byte[] secret;

    public LicenseService(TenantModuleMapper mapper,
                          ObjectMapper objectMapper,
                          ClusterSignals clusterSignals,
                          @Value("${energy.license.secret:}") String configuredSecret) {
        this.mapper = mapper;
        this.objectMapper = objectMapper;
        this.clusterSignals = clusterSignals;
        if (configuredSecret == null || configuredSecret.isBlank()) {
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            this.secret = random;
            log.warn("energy.license.secret 未配置：使用随机签名密钥，重启后未激活的激活码失效；生产请配置固定值");
        } else {
            // 复审 P2-7：弱口令密钥可被持码离线爆破，配置即要求足够熵，不达标 fail-fast
            if (configuredSecret.length() < MIN_SECRET_CHARS) {
                throw new IllegalStateException("energy.license.secret 至少 " + MIN_SECRET_CHARS
                        + " 字符（当前 " + configuredSecret.length() + "），请使用 openssl rand -base64 32 生成");
            }
            this.secret = configuredSecret.getBytes(StandardCharsets.UTF_8);
        }
    }

    // ==================== 查询 ====================

    /** 租户模块授权状态：全模块清单 + 各自开通/到期。 */
    public List<Map<String, Object>> status(Long tenantId) {
        // 一次拉全部行，内存组装（复审 P3-5：原每模块 selectOne，15 次 N+1）
        Map<String, TenantModule> rows = new LinkedHashMap<>();
        for (TenantModule m : mapper.selectByTenantId(tenantId)) {
            rows.put(m.getModuleCode(), m);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        // 只返回租户可见模块（隐藏 admin 平台管理门禁标记，见 ModuleCatalog.tenantVisible）
        for (ModuleCatalog.ModuleDef def : ModuleCatalog.tenantVisible()) {
            TenantModule row0 = rows.get(def.code());
            boolean expiredRow = row0 != null && row0.getExpiresAt() != null
                    && !row0.getExpiresAt().isAfter(LocalDateTime.now());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("code", def.code());
            row.put("name", def.name());
            row.put("tier", def.tier().name());
            row.put("group", def.group());
            row.put("granted", def.tier() == ModuleCatalog.Tier.FREE
                    || (row0 != null && row0.getEnabled() == 1 && !expiredRow));
            row.put("expired", expiredRow);
            row.put("expiresAt", row0 == null ? null : row0.getExpiresAt());
            out.add(row);
        }
        return out;
    }

    // ==================== 签发与激活 ====================

    /**
     * 生成激活码（admin 页展示/复制给客户；客户在租户侧输入激活）。
     *
     * <p>复审 P2-6：激活码绑定目标租户，activate 校验一致——防止一码多租户重放（按租户计费口径）。</p>
     *
     * @param tenantId 目标租户（码只能被该租户激活）
     * @param modules 付费模块码集合（须为 premium 且已注册）
     * @param expiry 授权到期日
     */
    public String generate(Long tenantId, List<String> modules, LocalDate expiry) {
        // 复审 P2-1：BusinessException(String) 默认 500——入参校验一律显式 400
        if (tenantId == null || tenantId <= 0) {
            throw new BusinessException(400, "激活码须绑定目标租户");
        }
        if (modules == null || modules.isEmpty() || modules.size() > MAX_MODULES) {
            throw new BusinessException(400, "激活码须包含 1-" + MAX_MODULES + " 个模块");
        }
        if (expiry == null || expiry.isBefore(LocalDate.now().plusDays(1))
                || expiry.isAfter(LocalDate.now().plusYears(MAX_EXPIRY_YEARS))) {
            throw new BusinessException(400, "授权到期日须在明天至 " + MAX_EXPIRY_YEARS + " 年内");
        }
        for (String code : modules) {
            ModuleCatalog.ModuleDef def = ModuleCatalog.byCode(code)
                    .orElseThrow(() -> new BusinessException(400, "未知模块: " + code));
            if (def.tier() != ModuleCatalog.Tier.PREMIUM) {
                throw new BusinessException(400, "免费模块无需签发授权: " + code);
            }
        }
        return codeFor(tenantId, modules, expiry);
    }

    /** 构造激活码（不校验入参——activate 侧有完整到期校验，测试也需要构造已过期码）。 */
    String codeFor(Long tenantId, List<String> modules, LocalDate expiry) {
        try {
            String payload = objectMapper.writeValueAsString(Map.of(
                    "tenantId", tenantId,
                    "modules", modules.stream().sorted().toList(),
                    "expiry", expiry.format(DateTimeFormatter.ISO_LOCAL_DATE)));
            byte[] sig = hmac(payload.getBytes(StandardCharsets.UTF_8));
            return CODE_PREFIX
                    + Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8))
                    + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(trim(sig));
        } catch (Exception e) {
            throw new IllegalStateException("激活码生成失败", e);
        }
    }

    /** 构造旧格式激活码（payload 无 tenantId；仅测试用——验证 activate 对升级前存量码的兼容拒收）。 */
    String codeForLegacy(List<String> modules, LocalDate expiry) {
        try {
            String payload = objectMapper.writeValueAsString(Map.of(
                    "modules", modules.stream().sorted().toList(),
                    "expiry", expiry.format(DateTimeFormatter.ISO_LOCAL_DATE)));
            byte[] sig = hmac(payload.getBytes(StandardCharsets.UTF_8));
            return CODE_PREFIX
                    + Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8))
                    + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(trim(sig));
        } catch (Exception e) {
            throw new IllegalStateException("激活码生成失败", e);
        }
    }

    /**
     * 激活：验签 + 验期 → 逐模块 upsert tenant_module（enabled=1, expires_at）。
     *
     * @return 激活的模块与到期日
     */
    @Transactional
    public Map<String, Object> activate(Long tenantId, String code) {
        if (code == null || !code.startsWith(CODE_PREFIX)) {
            throw new BusinessException(400, "激活码格式错误");
        }
        String rest = code.substring(CODE_PREFIX.length());
        String[] parts = rest.split("\\.");
        if (parts.length != 2) {
            throw new BusinessException(400, "激活码格式错误");
        }
        String payload;
        try {
            byte[] payloadBytes = Base64.getUrlDecoder().decode(parts[0]);
            payload = new String(payloadBytes, StandardCharsets.UTF_8);
            byte[] expected = trim(hmac(payloadBytes));
            byte[] actual = Base64.getUrlDecoder().decode(parts[1]);
            byte[] canonicalActual = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(actual).getBytes(StandardCharsets.US_ASCII);
            byte[] providedSignature = parts[1].getBytes(StandardCharsets.US_ASCII);
            if (!MessageDigest.isEqual(canonicalActual, providedSignature)
                    || !MessageDigest.isEqual(expected, actual)) {
                throw new BusinessException(400, "激活码签名校验失败（伪造或拷贝不完整）");
            }
        } catch (IllegalArgumentException e) {
            throw new BusinessException(400, "激活码 base64 解码失败");
        }
        JsonNode node;
        try {
            node = objectMapper.readTree(payload);
        } catch (Exception e) {
            throw new BusinessException(400, "激活码载荷非法");
        }
        // 复审 P2-6/P3-7：先验归属再验期——旧格式缺绑定与过期交叉时，报「缺少租户绑定」（重签）而非误导性的「已过期」
        JsonNode tidNode = node.get("tenantId");
        if (tidNode == null || !tidNode.canConvertToLong()) {
            throw new BusinessException(400, "激活码缺少租户绑定，请重新签发");
        }
        if (tidNode.asLong() != tenantId) {
            throw new BusinessException(403, "激活码不属于当前租户，请核对签发对象");
        }
        LocalDate expiry;
        try {
            expiry = LocalDate.parse(node.get("expiry").asText());
        } catch (java.time.format.DateTimeParseException e) {
            throw new BusinessException(400, "激活码到期日非法");
        }
        if (expiry.isBefore(LocalDate.now())) {
            throw new BusinessException(400, "激活码已过期（授权期至 " + expiry + "）");
        }
        JsonNode modulesNode = node.get("modules");
        if (modulesNode == null || !modulesNode.isArray() || modulesNode.isEmpty()) {
            throw new BusinessException(400, "激活码不含模块清单");
        }
        List<String> modules = new ArrayList<>();
        modulesNode.forEach(n -> modules.add(n.asText()));

        LocalDateTime expiresAt = expiry.plusDays(1).atStartOfDay().minusSeconds(1); // 当日 23:59:59
        int granted = 0;
        for (String code0 : modules) {
            ModuleCatalog.ModuleDef def = ModuleCatalog.byCode(code0)
                    .orElseThrow(() -> new BusinessException(400, "激活码含未知模块: " + code0));
            // 复审 P2-4：PG 原生 upsert——insert+catch 回读在约束冲突后事务 aborted，必 500；
            // SQL 内 GREATEST 保证重放更早到期的码不会缩短已有长授权（复审 P3-3）
            mapper.upsertGrant(tenantId, code0, def.name(), 100, expiresAt);
            granted++;
        }
        log.info("模块激活: tenantId={}, modules={}, expiry={}", tenantId, modules, expiry);
        // 复审 P1-2：与 grant/revoke 同口径立即生效，不等 60s TTL
        clusterSignals.evictAfterCommit(ClusterSignals.Cache.TENANT_MODULE, tenantId.toString());
        return Map.of("activated", modules, "expiresAt", expiry.toString());
    }

    // ==================== 直接开通/吊销（admin 在线操作） ====================

    /** 直接开通（免激活码，admin 在线授予，指定到期日；平台侧计费动作，接口层限 SUPER_ADMIN——复审 P1-2）。
     * <p>计费安全（2026-11-05 方案 A）：付费模块（premium）禁止直接开通——开通必须走激活码
     * （签发 EMSL1 码 → 客户激活），杜绝平台操作绕过付费凭证；grant 仅保留免费模块。</p> */
    @Transactional
    public void grant(Long tenantId, String moduleCode, LocalDate expiry) {
        ModuleCatalog.ModuleDef def = ModuleCatalog.byCode(moduleCode)
                .orElseThrow(() -> new BusinessException(400, "未知模块: " + moduleCode));
        if (def.tier() == ModuleCatalog.Tier.PREMIUM) {
            throw new BusinessException(400,
                    "付费模块不可直接开通，请先签发激活码并交由客户激活（" + moduleCode + "）");
        }
        LocalDateTime expiresAt = expiry == null ? null
                : expiry.plusDays(1).atStartOfDay().minusSeconds(1); // 当日 23:59:59
        // grant 允许 admin 主动调整（含缩短/清空为永久），故不复用 upsert 的 GREATEST 保留语义
        mapper.upsertGrantRaw(tenantId, moduleCode, def.name(), expiresAt);
        log.info("模块开通: tenantId={}, module={}, expiry={}", tenantId, moduleCode, expiry);
        clusterSignals.evictAfterCommit(ClusterSignals.Cache.TENANT_MODULE, tenantId.toString());
    }

    /** 吊销（停用付费模块；免费模块不可吊销）。
     * <p>吊销仅平台超管可用（TenantLicenseController 方法级），付费模块吊销后菜单按「过期锁定」处理。</p> */
    @Transactional
    public void revoke(Long tenantId, String moduleCode) {
        ModuleCatalog.ModuleDef def = ModuleCatalog.byCode(moduleCode)
                .orElseThrow(() -> new BusinessException(400, "未知模块: " + moduleCode));
        if (def.tier() == ModuleCatalog.Tier.FREE) {
            throw new BusinessException(400, "免费模块不可吊销: " + moduleCode);
        }
        TenantModule row = mapper.selectOne(new LambdaQueryWrapper<TenantModule>()
                .eq(TenantModule::getTenantId, tenantId)
                .eq(TenantModule::getModuleCode, moduleCode));
        if (row == null) {
            throw new BusinessException(404, "该模块未开通");
        }
        row.setEnabled(0);
        row.setExpiresAt(null);
        mapper.updateById(row);
        log.info("模块吊销: tenantId={}, module={}", tenantId, moduleCode);
        clusterSignals.evictAfterCommit(ClusterSignals.Cache.TENANT_MODULE, tenantId.toString());
    }

    // ==================== 内部 ====================

    private byte[] hmac(byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (NoSuchAlgorithmException | java.security.InvalidKeyException e) {
            throw new IllegalStateException("HMAC 不可用", e);
        }
    }

    /** 签名截前 16 字节（128 位足够防伪造且缩短激活码） */
    private static byte[] trim(byte[] sig) {
        byte[] out = new byte[16];
        System.arraycopy(sig, 0, out, 0, out.length);
        return out;
    }
}
