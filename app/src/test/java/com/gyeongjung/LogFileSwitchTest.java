package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.core.joran.spi.JoranException;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LogFileSwitchTest {

    private static final String LOG_FILE = "LOG_FILE";

    private final LoggerContext context = new LoggerContext();
    private String original;

    // 스프링은 logging.file.name을 이 시스템 속성으로 넘긴다. 앞선 시험이 남긴 값이 섞이지 않게 비우고 되돌린다.
    @BeforeEach
    void clearLogFile() {
        original = System.clearProperty(LOG_FILE);
    }

    @AfterEach
    void restoreLogFile() {
        context.stop();
        if (original != null) {
            System.setProperty(LOG_FILE, original);
        }
    }

    @Test
    void 파일_이름이_없으면_표준_출력에만_쓴다() throws JoranException {
        // when
        Logger root = configuredRoot();

        // then
        assertThat(root.getAppender("CONSOLE")).isNotNull();
        assertThat(root.getAppender("FILE")).isNull();
    }

    @Test
    void 파일_이름이_있으면_파일에도_쓴다(@TempDir Path directory) throws JoranException {
        // given
        context.putProperty(LOG_FILE, directory.resolve("app.log").toString());

        // when
        Logger root = configuredRoot();

        // then
        assertThat(root.getAppender("CONSOLE")).isNotNull();
        assertThat(root.getAppender("FILE")).isNotNull();
    }

    private Logger configuredRoot() throws JoranException {
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(context);
        configurator.doConfigure(getClass().getResource("/logback-spring.xml"));
        return context.getLogger(Logger.ROOT_LOGGER_NAME);
    }
}
