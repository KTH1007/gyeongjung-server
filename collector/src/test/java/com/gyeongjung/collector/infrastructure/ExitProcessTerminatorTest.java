package com.gyeongjung.collector.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.collector.application.port.out.ProcessTerminator;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ExitProcessTerminatorTest {

    @Test
    void 종료는_부른_스레드가_아닌_새_스레드에서_코드_1로_한다() throws Exception {
        // given
        CompletableFuture<Thread> exitThread = new CompletableFuture<>();
        AtomicInteger status = new AtomicInteger(-1);
        ProcessTerminator terminator =
                new ExitProcessTerminator(code -> {
                    status.set(code);
                    exitThread.complete(Thread.currentThread());
                });

        // when
        terminator.terminate();

        // then
        assertThat(exitThread.get(2, TimeUnit.SECONDS)).isNotSameAs(Thread.currentThread());
        assertThat(status).hasValue(1);
    }
}
