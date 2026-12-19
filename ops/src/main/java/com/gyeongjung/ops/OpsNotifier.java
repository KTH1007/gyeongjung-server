package com.gyeongjung.ops;

public interface OpsNotifier {

    // 알림이 실패했다고 수집이 멈추면 안 돼서 예외를 던지지 않는다.
    void notify(OpsAlert alert);
}
