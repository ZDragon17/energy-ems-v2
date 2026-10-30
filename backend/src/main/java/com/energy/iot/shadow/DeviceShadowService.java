package com.energy.iot.shadow;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.iot.shadow.mapper.DeviceShadowMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 设备影子服务（M2.1）：期望态/报告态分离，版本单调递增，
 * 合并语义为 JSON 浅合并（顶层键覆盖），与 AWS IoT / Azure DTU 同构。
 *
 * <p>报告态由遥测链路自动刷新（lastReportAt + reportedState 合并），
 * 期望态由平台侧命令下发流程写入，设备侧通过 $shadow 主题拉取差分。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DeviceShadowService {

    private final DeviceShadowMapper shadowMapper;
    private final ObjectMapper objectMapper;

    /**
     * 取设备影子（无则初始化空影子）。
     *
     * @param sn 设备序列号
     * @return 影子实体
     */
    public DeviceShadow get(String sn) {
        DeviceShadow shadow = shadowMapper.selectOne(
                new LambdaQueryWrapper<DeviceShadow>().eq(DeviceShadow::getDeviceSn, sn));
        if (shadow == null) {
            shadow = new DeviceShadow();
            shadow.setDeviceSn(sn);
            shadow.setDesiredState("{}");
            shadow.setReportedState("{}");
            shadow.setVersion(0L);
            shadow.setLastReportAt(LocalDateTime.now());
            shadowMapper.insert(shadow);
        }
        return shadow;
    }

    /**
     * 合并更新期望态（浅合并，null 值键删除语义不引入——删除走整键置 null 的显式约定）。
     *
     * @param sn    设备序列号
     * @param patch 期望态增量 JSON
     * @return 更新后的影子
     */
    public DeviceShadow mergeDesired(String sn, String patch) {
        DeviceShadow shadow = get(sn);
        String merged = shallowMerge(shadow.getDesiredState(), patch);
        shadow.setDesiredState(merged);
        shadow.setVersion(shadow.getVersion() + 1);
        shadow.setUpdateTime(LocalDateTime.now());
        shadowMapper.updateById(shadow);
        return shadow;
    }

    /**
     * 合并更新报告态（遥测链路调用，同 SN 并发由 version 乐观锁兜底重试一次）。
     *
     * @param sn    设备序列号
     * @param patch 报告态增量 JSON
     * @return 更新后的影子
     */
    public DeviceShadow mergeReported(String sn, String patch) {
        DeviceShadow shadow = get(sn);
        String merged = shallowMerge(shadow.getReportedState(), patch);
        shadow.setReportedState(merged);
        shadow.setVersion(shadow.getVersion() + 1);
        shadow.setLastReportAt(LocalDateTime.now());
        int updated = shadowMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<DeviceShadow>()
                        .eq(DeviceShadow::getId, shadow.getId())
                        .eq(DeviceShadow::getVersion, shadow.getVersion() - 1)
                        .set(DeviceShadow::getReportedState, merged)
                        .set(DeviceShadow::getVersion, shadow.getVersion())
                        .set(DeviceShadow::getLastReportAt, shadow.getLastReportAt()));
        if (updated == 0) {
            // 乐观锁冲突（并发上报）：重读重合一次；再冲突则放弃本帧影子刷新
            // （影子是辅助视图，丢一帧合并不影响遥测落库主链路）
            DeviceShadow fresh = get(sn);
            fresh.setReportedState(shallowMerge(fresh.getReportedState(), patch));
            fresh.setVersion(fresh.getVersion() + 1);
            fresh.setLastReportAt(LocalDateTime.now());
            shadowMapper.updateById(fresh);
        }
        return shadow;
    }

    /**
     * 期望态与报告态的差分（顶层键粒度）：desired 有而 reported 缺失或不等的键。
     *
     * @param sn 设备序列号
     * @return 差分 JSON（空对象表示已收敛一致）
     */
    public String delta(String sn) {
        DeviceShadow shadow = get(sn);
        try {
            JsonNode desired = objectMapper.readTree(shadow.getDesiredState());
            JsonNode reported = objectMapper.readTree(shadow.getReportedState());
            ObjectNode diff = objectMapper.createObjectNode();
            desired.fieldNames().forEachRemaining(field -> {
                JsonNode want = desired.get(field);
                JsonNode have = reported.get(field);
                if (have == null || !want.equals(have)) {
                    diff.set(field, want);
                }
            });
            return objectMapper.writeValueAsString(diff);
        } catch (Exception e) {
            throw new BusinessException("影子差分计算失败: " + e.getMessage());
        }
    }

    /** JSON 顶层浅合并：patch 键覆盖 base 同名键 */
    private String shallowMerge(String base, String patch) {
        try {
            ObjectNode baseNode = (ObjectNode) objectMapper.readTree(base == null || base.isBlank() ? "{}" : base);
            ObjectNode patchNode = (ObjectNode) objectMapper.readTree(patch == null || patch.isBlank() ? "{}" : patch);
            baseNode.setAll(patchNode);
            return objectMapper.writeValueAsString(baseNode);
        } catch (Exception e) {
            throw new BusinessException("影子 JSON 合并失败: " + e.getMessage());
        }
    }
}
