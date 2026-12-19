package com.gyeongjung.ops.internal;

import com.gyeongjung.ops.OpsNotifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class OpsConfig {

    // 웹훅이 없으면(로컬, 시험) 디스코드로 보내지 않고 로그로만 남긴다.
    @Bean
    OpsNotifier opsNotifier(
            @Value("${ops.discord.webhook-url:}") String webhookUrl,
            @Value("${ops.environment}") String environment) {
        if (webhookUrl.isBlank()) {
            return new LoggingOpsNotifier(environment);
        }
        return new DiscordOpsNotifier(webhookUrl, environment);
    }
}
