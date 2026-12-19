package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.collector.application.port.out.ProcessTerminator;
import java.util.function.IntConsumer;

// 감시 스레드에서 바로 부르면 종료 처리가 그 스레드의 실행기 정리를 기다리며 막힐 수 있어 새 스레드에서 부른다.
public class ExitProcessTerminator implements ProcessTerminator {

    private final IntConsumer exit;

    public ExitProcessTerminator() {
        this(System::exit);
    }

    ExitProcessTerminator(IntConsumer exit) {
        this.exit = exit;
    }

    @Override
    public void terminate() {
        Thread.ofPlatform().name("watchdog-exit").start(() -> exit.accept(1));
    }
}
