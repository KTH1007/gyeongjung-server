package com.gyeongjung.ops;

// 서비스 고장을 운영 디스코드 채널에 알리는 한 건. 승객에게 가는 지연 알림(웹푸시)과 다르다.
public record OpsAlert(Severity severity, String title, String detail) {

    public enum Severity {
        INFO,
        WARN,
        CRITICAL
    }

    // 웹훅이 비어 로그로만 남을 때도 디스코드에서 보던 문장 그대로 찾을 수 있게 한 모양으로 쓴다.
    public String format(String environment) {
        return "[" + environment + "] " + severity + " " + title + "\n" + detail;
    }
}
