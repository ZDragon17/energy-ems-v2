package com.energy.billing.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Data
@Component
@ConfigurationProperties(prefix = "energy.billing.metering")
public class BillingMeteringProperties {

    private Map<String, List<String>> metersBySite = new HashMap<>();
}
