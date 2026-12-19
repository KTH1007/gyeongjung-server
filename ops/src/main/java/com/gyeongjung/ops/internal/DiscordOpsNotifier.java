package com.gyeongjung.ops.internal;

import com.gyeongjung.ops.OpsAlert;
import com.gyeongjung.ops.OpsNotifier;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.json.JsonMapper;

@Slf4j
public class DiscordOpsNotifier implements OpsNotifier {

    private static final int CONTENT_LIMIT = 2000;
    // 폴링 스레드에서 보내므로 오래 붙잡히지 않게 짧게 둔다.
    private static final Duration TIMEOUT = Duration.ofSeconds(3);

    private final RestClient restClient;
    private final URI webhook;
    private final String environment;
    private final JsonMapper json = JsonMapper.builder().build();

    public DiscordOpsNotifier(String webhookUrl, String environment) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(TIMEOUT);
        requestFactory.setReadTimeout(TIMEOUT);
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
        this.webhook = URI.create(webhookUrl);
        this.environment = environment;
    }

    // 재시도하지 않는다(설계 9.3). 실패는 WARN 한 줄로 남긴다.
    @Override
    public void notify(OpsAlert alert) {
        String body =
                json.writeValueAsString(Map.of("content", truncate(alert.format(environment))));
        try {
            restClient
                    .post()
                    .uri(webhook)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientResponseException e) {
            log.warn("디스코드 알림 실패 (HTTP {}): {}", e.getStatusCode().value(), alert.title());
        } catch (RuntimeException e) {
            // Spring 예외 메시지에 웹훅 주소가 들어 있어서 예외 종류만 남긴다.
            log.warn(
                    "디스코드 알림 실패 ({}): {}",
                    NestedExceptionUtils.getMostSpecificCause(e).getClass().getSimpleName(),
                    alert.title());
        }
    }

    private static String truncate(String content) {
        if (content.length() <= CONTENT_LIMIT) {
            return content;
        }
        return content.substring(0, CONTENT_LIMIT);
    }
}
