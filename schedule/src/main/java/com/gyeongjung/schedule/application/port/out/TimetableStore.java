package com.gyeongjung.schedule.application.port.out;

import com.gyeongjung.schedule.TimetableKind;
import com.gyeongjung.schedule.application.TimetableRow;
import java.time.Instant;
import java.util.List;

public interface TimetableStore {

    // 지우고 다시 넣으므로 트랜잭션 안에서 불러야 한다. 밖에서 부르면 실패했을 때 그 역의 시간표가 사라진다.
    void replace(TimetableKind kind, String stationCode, List<TimetableRow> rows, Instant now);
}
