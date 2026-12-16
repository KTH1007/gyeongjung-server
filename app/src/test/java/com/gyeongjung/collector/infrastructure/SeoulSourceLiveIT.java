package com.gyeongjung.collector.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.collector.application.port.out.PositionSource;
import com.gyeongjung.shared.MySqlContainerSupport;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

// application.yml의 seoul.api 값과 SEOUL_KEY 자리표시자가 실제로 바인딩되는지 본다.
@SpringBootTest(
        properties = {
            "logging.file.name=build/test-logs/gyeongjung.log",
            "seoul.source=live",
            "SEOUL_KEY=test-key-7f3a9c"
        })
class SeoulSourceLiveIT extends MySqlContainerSupport {

    @Autowired private ApplicationContext context;

    @Test
    void 실시간_소스를_켜면_기본_설정과_환경변수_키로_서울_위치_소스를_만든다() {
        // when
        SeoulApiProperties properties = context.getBean(SeoulApiProperties.class);

        // then
        assertThat(properties)
                .isEqualTo(
                        new SeoulApiProperties(
                                "http://swopenapi.seoul.go.kr",
                                "test-key-7f3a9c",
                                Duration.ofSeconds(3),
                                Duration.ofSeconds(10)));
        assertThat(context.getBeansOfType(PositionSource.class)).hasSize(1);
    }
}
