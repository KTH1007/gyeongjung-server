package com.gyeongjung.collector.infrastructure;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

// 시간 제한이 1ms 미만이면 HttpURLConnection이 0, 즉 무한 대기로 받는다.
@Validated
@ConfigurationProperties("seoul.api")
public record SeoulApiProperties(
        @NotBlank String baseUrl,
        @NotBlank String key,
        @NotNull @DurationMin(millis = 1) Duration connectTimeout,
        @NotNull @DurationMin(millis = 1) Duration readTimeout) {

    // 기본 toString은 모든 칸을 출력해서 키가 로그에 남는다.
    @Override
    public String toString() {
        return "SeoulApiProperties[baseUrl="
                + baseUrl
                + ", key=***, connectTimeout="
                + connectTimeout
                + ", readTimeout="
                + readTimeout
                + "]";
    }
}
