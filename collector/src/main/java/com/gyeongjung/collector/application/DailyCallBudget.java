package com.gyeongjung.collector.application;

import com.gyeongjung.collector.application.port.out.ApiCallLedger;
import com.gyeongjung.shared.AppTimeZone;
import java.time.Instant;

public final class DailyCallBudget {

    // 서울 한도는 하루 1,000회이고 개발과 같은 키를 써서, 계획(900회) 위에 여유를 두고 950회에서 막는다.
    public static final int DAILY_LIMIT = 950;

    private final ApiCallLedger ledger;

    public DailyCallBudget(ApiCallLedger ledger) {
        this.ledger = ledger;
    }

    public boolean tryAcquire(Instant now) {
        return ledger.tryIncrement(AppTimeZone.inKst(now).toLocalDate(), DAILY_LIMIT, now);
    }
}
