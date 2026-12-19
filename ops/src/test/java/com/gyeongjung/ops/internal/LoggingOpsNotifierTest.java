package com.gyeongjung.ops.internal;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.gyeongjung.ops.OpsAlert;
import com.gyeongjung.ops.OpsAlert.Severity;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class LoggingOpsNotifierTest {

    @Test
    void 웹훅이_없으면_알림을_WARN_로그로_남긴다() {
        // given
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        Logger logger = (Logger) LoggerFactory.getLogger(LoggingOpsNotifier.class);
        logger.addAppender(logs);

        // when
        new LoggingOpsNotifier("dev").notify(new OpsAlert(Severity.WARN, "수집 끊김", "서울 호출이 5분째 실패"));

        // then
        logger.detachAppender(logs);
        assertThat(logs.list)
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.WARN);
                    assertThat(event.getFormattedMessage())
                            .isEqualTo("[dev] WARN 수집 끊김\n서울 호출이 5분째 실패");
                });
    }
}
