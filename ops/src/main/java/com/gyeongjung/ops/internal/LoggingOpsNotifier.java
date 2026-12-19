package com.gyeongjung.ops.internal;

import com.gyeongjung.ops.OpsAlert;
import com.gyeongjung.ops.OpsNotifier;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class LoggingOpsNotifier implements OpsNotifier {

    private final String environment;

    public LoggingOpsNotifier(String environment) {
        this.environment = environment;
    }

    @Override
    public void notify(OpsAlert alert) {
        log.warn("{}", alert.format(environment));
    }
}
