package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.collector.application.port.out.ApiCallLedger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

@RequiredArgsConstructor
public class JdbcApiCallLedger implements ApiCallLedger {

    // INSERT IGNORE는 중복 말고 다른 오류도 삼켜서, 중복일 때만 아무것도 안 바꾸는 방식을 쓴다.
    private static final String CREATE_DAY =
            "insert into api_call_ledger (call_date, calls, created_at, updated_at)"
                    + " values (?, 0, ?, ?) on duplicate key update call_date = call_date";

    // 조건 확인과 증가가 한 문장이라 동시에 불러도 MySQL 행 잠금으로 한도를 넘지 않는다.
    private static final String INCREMENT =
            "update api_call_ledger set calls = calls + 1, updated_at = ?"
                    + " where call_date = ? and calls < ?";

    // 녹화본 재생은 호출 예산을 쓰지 않아 그날 행이 없을 수 있다. 그때도 호출 수는 0으로 둔다.
    // 잠금을 잃은 worker가 늦게 끝나도 새 시각을 옛 시각으로 되돌리지 않게 큰 값을 남긴다.
    private static final String RECORD_SUCCESS =
            "insert into api_call_ledger (call_date, calls, last_success_at, created_at, updated_at)"
                    + " values (?, 0, ?, ?, ?)"
                    + " on duplicate key update last_success_at ="
                    + " greatest(coalesce(last_success_at, ?), ?), updated_at = ?";

    private final JdbcTemplate jdbc;

    @Override
    public boolean tryIncrement(LocalDate kstDate, int limit, Instant now) {
        LocalDateTime at = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        jdbc.update(CREATE_DAY, kstDate, at, at);
        return jdbc.update(INCREMENT, at, kstDate, limit) == 1;
    }

    @Override
    public int callsOn(LocalDate kstDate) {
        List<Integer> calls =
                jdbc.queryForList(
                        "select calls from api_call_ledger where call_date = ?",
                        Integer.class,
                        kstDate);
        return calls.isEmpty() ? 0 : calls.getFirst();
    }

    @Override
    public void recordSuccess(LocalDate kstDate, Instant at) {
        LocalDateTime utc = LocalDateTime.ofInstant(at, ZoneOffset.UTC);
        jdbc.update(RECORD_SUCCESS, kstDate, utc, utc, utc, utc, utc, utc);
    }
}
