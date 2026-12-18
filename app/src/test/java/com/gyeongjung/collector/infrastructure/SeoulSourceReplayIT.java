package com.gyeongjung.collector.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.collector.application.port.out.PositionSource;
import com.gyeongjung.shared.MySqlContainerSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

// 로컬(local 프로필의 seoul.source=replay)은 키 없이 서울 API 대신 녹화본으로 돌아야 한다.
@SpringBootTest(
        properties = {"logging.file.name=build/test-logs/gyeongjung.log", "seoul.source=replay"})
class SeoulSourceReplayIT extends MySqlContainerSupport {

    @Autowired private ApplicationContext context;

    @Test
    void 재생_소스를_켜면_키_없이_녹화본으로_서울_위치_소스를_만든다() {
        // when
        PositionSource source = context.getBean(PositionSource.class);

        // then
        assertThat(source).isInstanceOf(ReplayPositionSource.class);
        assertThat(source.fetch().events()).hasSize(26);
        assertThat(context.getBeansOfType(SeoulApiProperties.class)).isEmpty();
        assertThat(context.getBean(PollingLoop.class).isRunning()).isFalse();
    }
}
