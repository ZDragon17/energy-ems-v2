package com.energy.alert.service;

import com.energy.alert.entity.AlertRule;
import com.energy.alert.mapper.AlertRuleMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link AlertSilenceService} 单元测试。
 *
 * <p>纯 Mockito，不连 Redis/数据库；覆盖静默接口跨租户越权（走查切片4 P1-3）：
 * site_id=null 的「全部站点」兜底规则 assertSiteVisible(null) 不设防，
 * 必须靠租户归属校验拦截他租户操作。</p>
 */
@ExtendWith(MockitoExtension.class)
class AlertSilenceServiceTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private AlertRuleMapper alertRuleMapper;

    @InjectMocks
    private AlertSilenceService alertSilenceService;

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("他租户 site_id=null 兜底规则不可静默 → 404 且不写 Redis")
    @SuppressWarnings("unchecked")
    void should_reject404_when_ruleBelongsToAnotherTenant_and_siteIsNull() {
        TenantContext.setTenantId(2L);
        AlertRule foreign = new AlertRule();
        foreign.setId(9L);
        foreign.setTenantId(3L);
        foreign.setSiteId(null);
        when(alertRuleMapper.selectById(9L)).thenReturn(foreign);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> alertSilenceService.silence(9L, 30));

        assertEquals(404, ex.getCode());
        verifyNoInteractions(stringRedisTemplate);
    }

    @Test
    @DisplayName("本租户 site_id=null 兜底规则允许静默 → 写 Redis")
    @SuppressWarnings("unchecked")
    void should_allow_when_ruleBelongsToCurrentTenant_and_siteIsNull() {
        TenantContext.setTenantId(2L);
        AlertRule own = new AlertRule();
        own.setId(10L);
        own.setTenantId(2L);
        own.setSiteId(null);
        when(alertRuleMapper.selectById(10L)).thenReturn(own);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        SetOperations<String, String> setOps = mock(SetOperations.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOps);
        when(stringRedisTemplate.opsForSet()).thenReturn(setOps);

        alertSilenceService.silence(10L, 30);

        verify(valueOps).set(eq("alert:silence:10"), eq("1"), eq(Duration.ofMinutes(30)));
        verify(setOps).add("alert:silence:index", "10");
    }

    @Test
    @DisplayName("本租户规则但站点不可见 → SecurityException 且不写 Redis")
    void should_reject_when_siteNotVisible() {
        TenantContext.setTenantId(2L);
        TenantContext.setVisibleSiteIds(Set.of(100L));
        AlertRule own = new AlertRule();
        own.setId(11L);
        own.setTenantId(2L);
        own.setSiteId(200L);
        when(alertRuleMapper.selectById(11L)).thenReturn(own);

        assertThrows(SecurityException.class, () -> alertSilenceService.silence(11L, 30));
        verifyNoInteractions(stringRedisTemplate);
    }
}
