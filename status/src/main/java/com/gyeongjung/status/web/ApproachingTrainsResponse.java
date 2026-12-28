package com.gyeongjung.status.web;

import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.TrainStatus;
import com.gyeongjung.station.LineDirection;
import com.gyeongjung.station.Station;
import com.gyeongjung.status.application.ApproachingTrain;
import com.gyeongjung.status.application.ApproachingTrains;
import com.gyeongjung.status.application.CollectionState;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

record ApproachingTrainsResponse(
        StationSummary station,
        LineDirection direction,
        @Schema(
                        description =
                                "위치 수집 상태. OK는 정상, DELAYED는 5분 넘게 수집에 성공하지 못해 목록이 오래됐을 수 있음,"
                                        + " CLOSED는 수집을 쉬는 시간(01:00~05:00). lastCollectedAt은 마지막으로 수집에 성공한 시각이고 한 번도 없으면 null")
                CollectionState collection,
        List<TrainResponse> trains) {

    static ApproachingTrainsResponse from(ApproachingTrains found) {
        Station station = found.station();
        return new ApproachingTrainsResponse(
                new StationSummary(station.code(), station.name(), station.observable()),
                found.direction(),
                found.collection(),
                found.trains().stream().map(TrainResponse::from).toList());
    }

    record StationSummary(String code, String name, boolean observable) {}

    record CurrentStation(String code, String name) {}

    record TrainResponse(
            String trainNo,
            String destination,
            boolean express,
            boolean lastTrain,
            @Schema(description = "마지막으로 확인된 역. 이미 출발했을 수 있다") CurrentStation currentStation,
            TrainStatus trainStatus,
            @Schema(description = "요청한 역까지 남은 역 수. 0이면 그 역에서 마지막으로 확인된 열차다") int stopsAway,
            Instant lastSeenAt) {

        static TrainResponse from(ApproachingTrain train) {
            PositionEvent position = train.position();
            Station current = train.approach().current();
            return new TrainResponse(
                    position.trainNo(),
                    train.approach().destination().name(),
                    position.express(),
                    position.lastCar(),
                    new CurrentStation(current.code(), current.name()),
                    position.status(),
                    train.approach().stopsAway(),
                    position.receivedAt());
        }
    }
}
