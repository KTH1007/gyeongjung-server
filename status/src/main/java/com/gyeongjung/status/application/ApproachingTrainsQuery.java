package com.gyeongjung.status.application;

import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.RecentPositions;
import com.gyeongjung.shared.BusinessException;
import com.gyeongjung.shared.CommonErrorCode;
import com.gyeongjung.station.Approach;
import com.gyeongjung.station.LineDirection;
import com.gyeongjung.station.Station;
import com.gyeongjung.station.StationLine;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class ApproachingTrainsQuery {

    // 달리는 열차도 위치가 한동안 안 올 수 있다. 운영 데이터에서 운행 중 간격이 20분을 넘은 것은 68,701건 중 2건이다.
    private static final Duration ON_THE_WAY = Duration.ofMinutes(20);
    // 출발은 알려 주지 않아서, 역에 있는 열차는 서울 API가 목록에서 빼는 5분까지만 있다고 본다.
    private static final Duration AT_STATION = Duration.ofMinutes(5);

    private static final Comparator<ApproachingTrain> NEAREST_FIRST =
            Comparator.comparingInt((ApproachingTrain train) -> train.approach().stopsAway())
                    .thenComparing(
                            train -> train.position().receivedAt(), Comparator.reverseOrder());

    private final StationLine line;
    private final RecentPositions positions;
    private final Clock clock;
    // 요청마다 같은 경고가 쌓이지 않게, 모르는 역은 처음 볼 때만 남긴다.
    private final Set<String> warnedStationIds = ConcurrentHashMap.newKeySet();

    public ApproachingTrains find(String stationCode, LineDirection direction) {
        Station station =
                line.findByCode(stationCode)
                        .orElseThrow(() ->
                                new BusinessException(
                                        StationErrorCode.STATION_NOT_FOUND, "없는 역입니다"));
        if (!line.directionsOf(stationCode).contains(direction)) {
            throw new BusinessException(CommonErrorCode.INVALID_REQUEST, "이 역에서 갈 수 없는 방면입니다");
        }
        Instant now = clock.instant();
        CollectionState collection = CollectionState.of(now, positions.lastCollectedAt());
        // 위치가 오지 않는 역은 열차가 지나갔는지 알 수 없어서, 틀린 목록 대신 빈 목록을 준다.
        List<ApproachingTrain> trains =
                station.observable() ? trainsToward(station, direction, now) : List.of();
        return new ApproachingTrains(station, direction, collection, trains);
    }

    private List<ApproachingTrain> trainsToward(
            Station station, LineDirection direction, Instant now) {
        List<ApproachingTrain> trains = new ArrayList<>();
        for (PositionEvent position : positions.latestPerTrain(now.minus(ON_THE_WAY))) {
            warnIfUnknown(position.stationId(), position.stationName());
            warnIfUnknown(position.destinationId(), position.destinationName());
            Optional<Approach> approach =
                    line.approach(position.stationId(), position.destinationId(), station.code());
            if (approach.isEmpty() || approach.get().direction() != direction) {
                continue;
            }
            Duration validFor = approach.get().stopsAway() == 0 ? AT_STATION : ON_THE_WAY;
            if (position.receivedAt().isBefore(now.minus(validFor))) {
                continue;
            }
            trains.add(new ApproachingTrain(position, approach.get()));
        }
        trains.sort(NEAREST_FIRST);
        return trains;
    }

    private void warnIfUnknown(String seoulId, String name) {
        if (line.findBySeoulId(seoulId).isEmpty() && warnedStationIds.add(seoulId)) {
            log.warn("역 표에 없는 역이라 그 열차를 뺀다: {} {}", seoulId, name);
        }
    }
}
