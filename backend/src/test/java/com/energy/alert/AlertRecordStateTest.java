package com.energy.alert;

import com.energy.alert.entity.AlertRecord;
import com.energy.alert.mapper.AlertRecordMapper;
import com.energy.alert.service.AlertRecordService;
import com.energy.common.exception.BusinessException;
import com.energy.common.observability.BusinessMetrics;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AlertRecordService} 状态机单元测试（手工确认/恢复）。
 *
 * <p>纯 Mockito：ack 条件更新失败（并发已恢复/已确认）→ 409；recover 幂等——
 * 已 recovered 重复调用不重写首次恢复时间、不重复计数；租户越权记录按 404 处理。</p>
 */
@ExtendWith(MockitoExtension.class)
class AlertRecordStateTest {

    /**
     * 纯 Mockito 环境没有 Spring 启动时注册的 MyBatis-Plus 实体元数据，
     * 而 service 里 {@code LambdaUpdateWrapper.set(AlertRecord::getStatus, ...)}
     * 会立即把 lambda 解析成列名，缺 TableInfo 就抛
     * 「can not find lambda cache for this entity」。这里手工注册一次。
     */
    @BeforeAll
    static void initTableInfo() {
        if (TableInfoHelper.getTableInfo(AlertRecord.class) == null) {
            TableInfoHelper.initTableInfo(
                    new MapperBuilderAssistant(new MybatisConfiguration(), ""), AlertRecord.class);
        }
    }

    @Mock
    private AlertRecordMapper alertRecordMapper;

    @Mock
    private BusinessMetrics metrics;

    @InjectMocks
    private AlertRecordService alertRecordService;

    private static AlertRecord record(long id, String status) {
        AlertRecord r = new AlertRecord();
        r.setId(id);
        r.setTenantId(1L);
        r.setStatus(status);
        r.setOccurTime(LocalDateTime.now().minusHours(1));
        return r;
    }

    @Test
    @DisplayName("active 记录确认成功：条件更新生效，不使用整实体回写")
    void ackActiveSucceeds() {
        AlertRecord after = record(5L, "ack");
        when(alertRecordMapper.selectById(5L)).thenReturn(after, after);
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        AlertRecord out = alertRecordService.ack(5L);

        assertEquals("ack", out.getStatus());
        verify(alertRecordMapper).update(any(), any());
        verify(alertRecordMapper, never()).updateById(any(AlertRecord.class));
    }

    @Test
    @DisplayName("并发值回落已恢复后确认 → 409，不允许把 recovered 改回 ack")
    void ackAfterConcurrentRecoveryReturns409() {
        AlertRecord active = record(5L, "active");
        AlertRecord recovered = record(5L, "recovered");
        when(alertRecordMapper.selectById(5L)).thenReturn(active, recovered);
        when(alertRecordMapper.update(any(), any())).thenReturn(0);

        BusinessException e = assertThrows(BusinessException.class, () -> alertRecordService.ack(5L));

        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains("recovered"), "409 消息应暴露当前状态");
    }

    @Test
    @DisplayName("重复确认已 ack 记录 → 409（仅 active 可确认，不改 ackTime）")
    void ackAlreadyAckedReturns409() {
        AlertRecord acked = record(5L, "ack");
        when(alertRecordMapper.selectById(5L)).thenReturn(acked, acked);
        when(alertRecordMapper.update(any(), any())).thenReturn(0);

        BusinessException e = assertThrows(BusinessException.class, () -> alertRecordService.ack(5L));

        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains("ack"));
        verify(alertRecordMapper, never()).updateById(any(AlertRecord.class));
    }

    @Test
    @DisplayName("记录不存在（或他租户记录）→ 404，不泄露存在性")
    void ackMissingOrOtherTenantReturns404() {
        when(alertRecordMapper.selectById(5L)).thenReturn(null);
        assertEquals(404, assertThrows(BusinessException.class,
                () -> alertRecordService.ack(5L)).getCode());

        AlertRecord other = record(6L, "active");
        other.setTenantId(2L);
        when(alertRecordMapper.selectById(6L)).thenReturn(other);
        assertEquals(404, assertThrows(BusinessException.class,
                () -> alertRecordService.ack(6L)).getCode());
    }

    @Test
    @DisplayName("ack 记录恢复成功：保留 ackTime（只写 status/recoverTime），恢复计数一次")
    void recoverAckedRecordTransitions() {
        AlertRecord acked = record(7L, "ack");
        acked.setAckTime(LocalDateTime.now().minusMinutes(5));
        AlertRecord recovered = record(7L, "recovered");
        when(alertRecordMapper.selectById(7L)).thenReturn(acked, recovered);
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        AlertRecord out = alertRecordService.recover(7L);

        assertEquals("recovered", out.getStatus());
        verify(metrics).alertRecovered();
        verify(alertRecordMapper).update(any(), any());
        verify(alertRecordMapper, never()).updateById(any(AlertRecord.class));
    }

    @Test
    @DisplayName("重复恢复已 recovered 记录：幂等返回，不重写首次恢复时间、不重复计数")
    void recoverRepeatedIsIdempotent() {
        LocalDateTime first = LocalDateTime.now().minusMinutes(30);
        AlertRecord recovered = record(8L, "recovered");
        recovered.setRecoverTime(first);
        when(alertRecordMapper.selectById(8L)).thenReturn(recovered);

        AlertRecord out = alertRecordService.recover(8L);

        assertSame(recovered, out);
        assertEquals(first, out.getRecoverTime(), "首次恢复时间不得被重写");
        verify(alertRecordMapper, never()).update(any(), any());
        verify(metrics, never()).alertRecovered();
    }
}
