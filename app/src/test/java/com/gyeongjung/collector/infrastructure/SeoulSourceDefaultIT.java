package com.gyeongjung.collector.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.collector.application.port.out.PositionSource;
import com.gyeongjung.shared.MySqlContainerSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

// 로컬과 시험이 실제 키로 서울 API를 부르지 않도록, 아무것도 켜지 않은 기본 설정에서는 서울 소스가 없어야 한다.
@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class SeoulSourceDefaultIT extends MySqlContainerSupport {

    @Autowired private ApplicationContext context;

    @Test
    void 기본_설정에서는_서울_위치_소스를_만들지_않는다() {
        // when & then
        assertThat(context.getBeansOfType(PositionSource.class)).isEmpty();
        assertThat(context.getBeansOfType(SeoulApiProperties.class)).isEmpty();
        assertThat(context.getBeansOfType(PollingLoop.class)).isEmpty();
    }
}
