package com.energy.common.support;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.core.task.SimpleAsyncTaskExecutor;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "energy.cluster.enabled", havingValue = "true")
class ClusterSignalConfig {

    @Bean
    RedisMessageListenerContainer clusterSignalListener(RedisConnectionFactory factory, ClusterSignals signals) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(factory);
        container.setTaskExecutor(signals.receiverExecutor());
        container.setSubscriptionExecutor(new SimpleAsyncTaskExecutor("cluster-signal-subscription-"));
        container.addMessageListener((message, pattern) -> signals.receive(message.getBody()),
                new ChannelTopic(signals.channel()));
        return container;
    }
}
