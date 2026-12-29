package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

// 운영 worker는 실제 서울 API로 수집해야 한다. 기본값은 소스가 없어서, 운영 설정에서 켜지 않으면 수집이 조용히 멈춘다.
class ProdProfileSettingsTest {

    @Test
    void 운영_설정은_실시간_서울_소스를_켠다() throws IOException {
        // when
        PropertySource<?> prod =
                new YamlPropertySourceLoader()
                        .load("prod", new ClassPathResource("application-prod.yml"))
                        .getFirst();

        // then
        assertThat(prod.getProperty("seoul.source")).isEqualTo("live");
    }

    @Test
    void 운영_설정은_공휴일_배치를_켠다() throws IOException {
        // when
        PropertySource<?> prod =
                new YamlPropertySourceLoader()
                        .load("prod", new ClassPathResource("application-prod.yml"))
                        .getFirst();

        // then
        assertThat(prod.getProperty("holiday.batch.enabled")).isEqualTo(true);
    }

    @Test
    void 운영_설정은_시간표_배치를_켠다() throws IOException {
        // when
        PropertySource<?> prod =
                new YamlPropertySourceLoader()
                        .load("prod", new ClassPathResource("application-prod.yml"))
                        .getFirst();

        // then
        assertThat(prod.getProperty("timetable.batch.enabled")).isEqualTo(true);
    }

    @Test
    void 운영_설정은_알림_제목에_prod를_붙인다() throws IOException {
        // when
        PropertySource<?> prod =
                new YamlPropertySourceLoader()
                        .load("prod", new ClassPathResource("application-prod.yml"))
                        .getFirst();

        // then
        assertThat(prod.getProperty("ops.environment")).isEqualTo("prod");
    }
}
