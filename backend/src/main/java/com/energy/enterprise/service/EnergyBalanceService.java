package com.energy.enterprise.service;

import com.energy.common.exception.BusinessException;
import com.energy.enterprise.dto.DomainCapabilityRequests;
import com.energy.enterprise.engine.EnergyBalanceEngine;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 多能源服务：热力换算、管网损耗/效率折算与能源平衡核对。
 *
 * <p>结果为纯计算输出，不落独立表——通过 domain_event 留痕，
 * 便于与其他领域的对象/规则关联。</p>
 */
@Service
@RequiredArgsConstructor
public class EnergyBalanceService {

    private final DomainCapabilitySupport support;

    /** 执行能量平衡与热力换算。 */
    public Map<String, Object> compute(DomainCapabilityRequests.EnergyBalance request) {
        if (request == null) {
            throw new BusinessException("能量平衡请求不能为空");
        }
        support.requireSiteOwned(request.getSiteId());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("algorithmVersion", EnergyBalanceEngine.ALGORITHM_VERSION);
        if (request.getTemperatureC() != null) {
            EnergyBalanceEngine.EnthalpyResult enthalpy = EnergyBalanceEngine.enthalpy(
                    request.getMedium(), request.getTemperatureC(), request.getPressureMpa());
            result.put("enthalpy", enthalpy);
        }
        if (request.getVolume() != null && request.getReferenceTemperatureC() != null
                && request.getReferencePressureMpa() != null) {
            result.put("normalizedVolume", EnergyBalanceEngine.pressureVolumeCorrection(
                    request.getVolume(), request.getTemperatureC(), request.getPressureMpa(),
                    request.getReferenceTemperatureC(), request.getReferencePressureMpa()));
        }
        if (request.getInputEnergy() != null) {
            BigDecimal afterLoss = EnergyBalanceEngine.applyNetworkLoss(
                    request.getInputEnergy(), request.getLossPct());
            result.put("afterNetworkLoss", afterLoss);
            result.put("afterEfficiency",
                    EnergyBalanceEngine.applyEfficiency(afterLoss, request.getEfficiency()));
        }
        if (request.getInputs() != null && request.getOutputs() != null) {
            result.put("balance", EnergyBalanceEngine.balance(request.getInputs(), request.getOutputs(),
                    request.getTolerancePct()));
        }
        return result;
    }
}
