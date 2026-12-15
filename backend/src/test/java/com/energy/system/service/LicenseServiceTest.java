package com.energy.system.service;

import com.energy.system.entity.TenantModule;
import com.energy.system.mapper.TenantModuleMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;


/**
 * 激活码签发/激活单测：格式与验签、过期拒绝、免费积木拒签。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LicenseServiceTest {

    @Mock
    private TenantModuleMapper mapper;

    private LicenseService service;

    @BeforeEach
    void setUp() {
        service = new LicenseService(mapper, new ObjectMapper(),
                org.mockito.Mockito.mock(com.energy.common.support.ClusterSignals.class),
                "test-secret-0123456789-abcdef-0123456789");  // ≥32 字符（P2-7 fail-fast 下限）
        lenientWhen(mapper);
    }

    private void lenientWhen(TenantModuleMapper m) {
        when(m.upsertGrant(any(), anyString(), anyString(), anyInt(), any())).thenReturn(1);
    }

    @Test
    @DisplayName("签发→激活闭环：格式 EMSL1 前缀，激活后逐积木 upsert")
    void generateAndActivate() {
        String code = service.generate(7L, List.of("storage", "reports"), LocalDate.now().plusYears(1));
        assertTrue(code.startsWith("EMSL1."), code);

        var out = service.activate(7L, code);
        assertEquals(List.of("reports", "storage"), out.get("activated")); // 激活返回按字母序
    }

    @Test
    @DisplayName("过期激活码激活被拒（防御纵深：合法签发不会产生过期码，activate 仍兜底校验）")
    void expiredCodeRejected() {
        String code = service.codeFor(7L, List.of("storage"), LocalDate.now().minusDays(1));
        var e = assertThrows(com.energy.common.exception.BusinessException.class,
                () -> service.activate(7L, code));
        assertTrue(e.getMessage().contains("已过期"));
    }

    @Test
    @DisplayName("篡改签名被拒")
    void tamperedSignatureRejected() {
        String code = service.generate(7L, List.of("storage"), LocalDate.now().plusYears(1));
        // 末位改成「解码后必定不同」的字符：签名取 HMAC 前 16 字节 = 128 位，base64url
        // 无填充后为 22 字符（21×6 + 2），末位只有高 2 位是有效位，低 4 位解码时被丢弃。
        // 若只把末位换成任意不同字母，约 1/4 概率解码后仍是同一字节序列 → 验签照过、
        // 断言随机失败。这里翻转末位的高 2 位（有效位），保证解码结果必然改变。
        char last = code.charAt(code.length() - 1);
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        int flipped = alphabet.indexOf(last) ^ 0b110000;
        String tampered = code.substring(0, code.length() - 1) + alphabet.charAt(flipped);
        assertThrows(com.energy.common.exception.BusinessException.class,
                () -> service.activate(7L, tampered));
    }

    @Test
    @DisplayName("免费积木拒签（无需授权）；未知积木拒签")
    void freeModuleRejected() {
        assertThrows(com.energy.common.exception.BusinessException.class,
                () -> service.generate(7L, List.of("dashboard"), LocalDate.now().plusYears(1)));
        assertThrows(com.energy.common.exception.BusinessException.class,
                () -> service.generate(7L, List.of("not-exist"), LocalDate.now().plusYears(1)));
    }

    @Test
    @DisplayName("复审 P2-6：码绑定租户——跨租户激活拒收，旧格式无绑定拒收（提示重签）")
    void tenantBindingEnforced() {
        String code = service.generate(7L, List.of("storage"), LocalDate.now().plusYears(1));
        // 其他租户激活 → 拒收
        var e = assertThrows(com.energy.common.exception.BusinessException.class,
                () -> service.activate(8L, code));
        assertTrue(e.getMessage().contains("不属于当前租户"), e.getMessage());

        // 旧格式（payload 无 tenantId，升级前签发的存量码）→ 400 提示重签
        String legacy = service.codeForLegacy(List.of("storage"), LocalDate.now().plusYears(1));
        var e2 = assertThrows(com.energy.common.exception.BusinessException.class,
                () -> service.activate(7L, legacy));
        assertTrue(e2.getMessage().contains("缺少租户绑定"), e2.getMessage());
    }

    @Test
    @DisplayName("复审 P2-7：配置签名密钥不足 32 字符 → 启动 fail-fast")
    void weakSecretRejected() {
        var e = assertThrows(IllegalStateException.class, () ->
                new LicenseService(mapper, new ObjectMapper(),
                        org.mockito.Mockito.mock(com.energy.common.support.ClusterSignals.class), "short-secret"));
        assertTrue(e.getMessage().contains("至少 32"), e.getMessage());
    }

}
