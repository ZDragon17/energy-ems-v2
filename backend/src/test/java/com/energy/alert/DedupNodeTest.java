package com.energy.alert;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.alert.entity.AlertRecord;
import com.energy.alert.lf.AlertContext;
import com.energy.alert.lf.DedupNode;
import com.energy.alert.lf.ThresholdNode;
import com.energy.alert.mapper.AlertRecordMapper;
import com.energy.alert.service.AlertSilenceService;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Spy;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DedupNode} 单元测试（责任链去重收敛节点）。
 *
 * <p>纯 Mockito：静默前置短路、同规则+同设备已有未恢复（active/ack）记录时中断、
 * 无记录放行；并补充验证去重查询条件确实同时覆盖 active 与 ack（捕获 Wrapper 参数值）。</p>
 */
@ExtendWith(MockitoExtension.class)
class DedupNodeTest {

    /** 纯 Mockito 下补注册实体元数据，否则 Wrapper 渲染 SQL 时解析列名会抛 lambda cache 缺失。 */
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
    private AlertSilenceService alertSilenceService;

    /**
     * R154 起 DedupNode 依赖 ThresholdNode 清负缓存（读写 noActiveHint 这个 final map）。
     * 必须是真实实例：Mockito mock 走 Objenesis 跳过构造器，final 字段初始化器不执行 → map 为 null。
     */
    @Spy
    private ThresholdNode thresholdNode = new ThresholdNode(null, null);

    @InjectMocks
    private DedupNode dedupNode;

    private static AlertContext ctx() {
        AlertContext ctx = new AlertContext();
        ctx.setRuleId(301L);
        ctx.setDeviceId(42L);
        ctx.setMetric("temperature");
        ctx.setValue(new BigDecimal("95"));
        return ctx;
    }

    @Test
    @DisplayName("ruleId 为空（阈值未命中）→ 直接中断，不查库不查静默")
    void ruleIdNullStopsChain() {
        AlertContext ctx = ctx();
        ctx.setRuleId(null);

        assertFalse(dedupNode.shouldRun(ctx));
        verify(alertSilenceService, never()).isSilenced(any());
        verify(alertRecordMapper, never()).selectCount(any());
    }

    @Test
    @DisplayName("规则处于静默期 → 中断，且短路在去重查询之前")
    void silencedRuleStopsChain() {
        when(alertSilenceService.isSilenced(301L)).thenReturn(true);

        assertFalse(dedupNode.shouldRun(ctx()));
        verify(alertRecordMapper, never()).selectCount(any());
    }

    @Test
    @DisplayName("同规则+同设备已有未恢复（active/ack）记录 → 中断，不新建告警")
    void existingUnrecoveredRecordStopsChain() {
        when(alertSilenceService.isSilenced(301L)).thenReturn(false);
        when(alertRecordMapper.selectCount(any())).thenReturn(1L);

        assertFalse(dedupNode.shouldRun(ctx()));
    }

    @Test
    @DisplayName("无未恢复记录 → 放行")
    void passesWhenNoUnrecoveredRecord() {
        when(alertSilenceService.isSilenced(301L)).thenReturn(false);
        when(alertRecordMapper.selectCount(any())).thenReturn(0L);

        assertTrue(dedupNode.shouldRun(ctx()));
    }

    @Test
    @DisplayName("去重查询条件同时覆盖 active 与 ack（补充验证，不镜像整段 SQL）")
    void dedupQueryCoversActiveAndAck() {
        when(alertSilenceService.isSilenced(301L)).thenReturn(false);
        when(alertRecordMapper.selectCount(any())).thenReturn(0L);

        dedupNode.shouldRun(ctx());

        ArgumentCaptor<LambdaQueryWrapper<AlertRecord>> captor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(alertRecordMapper).selectCount(captor.capture());
        LambdaQueryWrapper<AlertRecord> wrapper = captor.getValue();
        // MyBatis-Plus 的 in() 是懒渲染：参数要等 SQL 片段生成时才写进参数表，
        // 直接读 getParamNameValuePairs() 永远是空表（旧断言因此恒失败，属测试写法问题）。
        String sql = wrapper.getSqlSegment();
        assertTrue(wrapper.getParamNameValuePairs().values().containsAll(Set.of("active", "ack")),
                "去重条件必须同时覆盖 active 与 ack，实际参数=" + wrapper.getParamNameValuePairs());
        assertTrue(sql.toUpperCase().contains("IN"), "状态条件应为 IN 而非等值比较");
    }
}
