package com.gyeongjung.status.web;

import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.TrainStatus;
import com.gyeongjung.station.LineDirection;
import com.gyeongjung.station.Station;
import com.gyeongjung.status.application.ApproachingTrain;
import com.gyeongjung.status.application.ApproachingTrains;
import com.gyeongjung.status.application.CollectionState;
import java.time.Instant;
import java.util.List;

record ApproachingTrainsResponse(
        StationSummary station,
        LineDirection direction,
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
            CurrentStation currentStation,
            TrainStatus trainStatus,
            int stopsAway,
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
