package com.gyeongjung.status.web;

import com.gyeongjung.station.LineDirection;
import com.gyeongjung.station.Station;
import com.gyeongjung.station.StationLine;
import java.util.List;

record StationResponse(
        String code, String name, boolean observable, List<DirectionResponse> directions) {

    static StationResponse of(Station station, StationLine line) {
        List<DirectionResponse> directions =
                line.directionsOf(station.code()).stream()
                        .map(direction ->
                                new DirectionResponse(direction, labelOf(station, direction)))
                        .toList();
        return new StationResponse(
                station.code(), station.name(), station.observable(), directions);
    }

    // 가좌까지는 용문행과 서울행이 같은 선로를 쓰고, 신촌부터는 서울행만 다닌다.
    private static String labelOf(Station station, LineDirection direction) {
        if (direction == LineDirection.MUNSAN) {
            return "문산 방면";
        }
        if (station.mainOrder() == null) {
            return "서울 방면";
        }
        return station.seoulOrder() == null ? "용문 방면" : "용문·서울 방면";
    }

    record DirectionResponse(LineDirection direction, String label) {}
}
