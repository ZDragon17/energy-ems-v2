package com.energy.alert.service;

import com.energy.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 告警静默服务。
 *
 * <p>对某条规则开启静默后，在 TTL 内该规则不再产生新告警。
 * 存储：Redis key {@code alert:silence:{ruleId}}，TTL=minutes*60 秒；
 * 另用集合 {@code alert:silence:index} 维护当前静默规则下标，便于列表查询。</p>
 */
@Service
@RequiredArgsConstructor
public class AlertSilenceService {

    private static final Logger log = LoggerFactory.getLogger(AlertSilenceService.class);

    private static final String KEY_PREFIX = "alert:silence:";
    private static final String INDEX_KEY = "alert:silence:index";

    private final StringRedisTemplate stringRedisTemplate;

    /**
     * 开启静默。
     *
     * @param ruleId  规则ID
     * @param minutes 静默时长（分钟）
     */
    public void silence(Long ruleId, int minutes) {
        if (ruleId == null) {
            throw new BusinessException("ruleId 不能为空");
        }
        if (minutes <= 0) {
            throw new BusinessException("静默时长必须大于 0 分钟");
        }
        String key = KEY_PREFIX + ruleId;
        stringRedisTemplate.opsForValue().set(key, "1", Duration.ofMinutes(minutes));
        stringRedisTemplate.opsForSet().add(INDEX_KEY, String.valueOf(ruleId));
        log.info("alert silenced: ruleId={} minutes={}", ruleId, minutes);
    }

    /**
     * 判断某规则当前是否处于静默期。
     *
     * @param ruleId 规则ID
     * @return true=静默中，本次不产生新告警
     */
    public boolean isSilenced(Long ruleId) {
        if (ruleId == null) {
            return false;
        }
        Boolean has = stringRedisTemplate.hasKey(KEY_PREFIX + ruleId);
        return Boolean.TRUE.equals(has);
    }

    /**
     * 列出当前仍在静默期内的规则ID。
     *
     * @return 规则ID列表（已过滤掉 TTL 到期的脏数据）
     */
    public List<Long> listActive() {
        Set<String> members = stringRedisTemplate.opsForSet().members(INDEX_KEY);
        List<Long> result = new ArrayList<>();
        if (members == null || members.isEmpty()) {
            return result;
        }
        for (String m : members) {
            try {
                Long ruleId = Long.valueOf(m);
                if (Boolean.TRUE.equals(stringRedisTemplate.hasKey(KEY_PREFIX + ruleId))) {
                    result.add(ruleId);
                } else {
                    // TTL 已过期，从下标里清理
                    stringRedisTemplate.opsForSet().remove(INDEX_KEY, m);
                }
            } catch (NumberFormatException ignore) {
                // 脏数据忽略
            }
        }
        return result;
    }
}
