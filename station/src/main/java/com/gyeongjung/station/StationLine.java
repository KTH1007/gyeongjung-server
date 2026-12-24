package com.gyeongjung.station;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

public final class StationLine {

    private final List<Station> stations;

    public StationLine(List<Station> stations) {
        this.stations = List.copyOf(stations);
    }

    public List<Station> stations() {
        return stations;
    }

    public Optional<Station> findByCode(String code) {
        return stations.stream().filter(station -> station.code().equals(code)).findFirst();
    }

    public Optional<Station> findBySeoulId(String seoulId) {
        return stations.stream().filter(station -> seoulId.equals(station.seoulId())).findFirst();
    }

    // 서울 API의 방향값은 일부 열차에서 운행 중에 바뀌어서 쓰지 않고, 역 순서와 종착역으로 구한다.
    public Optional<Approach> approach(
            String currentSeoulId, String destinationSeoulId, String targetCode) {
        Optional<Station> current = findBySeoulId(currentSeoulId);
        Optional<Station> destination = findBySeoulId(destinationSeoulId);
        Optional<Station> target = findByCode(targetCode);
        if (current.isEmpty() || destination.isEmpty() || target.isEmpty()) {
            return Optional.empty();
        }
        Optional<Approach> onMain =
                approachOn(Station::mainOrder, current.get(), destination.get(), target.get());
        if (onMain.isPresent()) {
            return onMain;
        }
        return approachOn(Station::seoulOrder, current.get(), destination.get(), target.get());
    }

    // 끝 역은 한쪽으로만 탈 수 있다.
    public List<LineDirection> directionsOf(String code) {
        Optional<Station> station = findByCode(code);
        if (station.isEmpty()) {
            return List.of();
        }
        List<LineDirection> directions = new ArrayList<>();
        if (hasStationBefore(station.get())) {
            directions.add(LineDirection.MUNSAN);
        }
        if (hasStationAfter(station.get())) {
            directions.add(LineDirection.YONGMUN);
        }
        return directions;
    }

    private static Optional<Approach> approachOn(
            Function<Station, Integer> order,
            Station current,
            Station destination,
            Station target) {
        Integer from = order.apply(current);
        Integer end = order.apply(destination);
        Integer at = order.apply(target);
        if (from == null || end == null || at == null) {
            return Optional.empty();
        }
        boolean towardYongmun = end > from;
        int stopsAway = towardYongmun ? at - from : from - at;
        int stopsToEnd = Math.abs(end - from);
        // 음수면 이미 지나갔고, 종착역이거나 그 너머면 탈 수 없다.
        if (stopsAway < 0 || stopsAway >= stopsToEnd) {
            return Optional.empty();
        }
        LineDirection direction = towardYongmun ? LineDirection.YONGMUN : LineDirection.MUNSAN;
        return Optional.of(new Approach(current, destination, direction, stopsAway));
    }

    private boolean hasStationBefore(Station station) {
        return stations.stream()
                .anyMatch(other ->
                        isBefore(other.mainOrder(), station.mainOrder())
                                || isBefore(other.seoulOrder(), station.seoulOrder()));
    }

    private boolean hasStationAfter(Station station) {
        return stations.stream()
                .anyMatch(other ->
                        isBefore(station.mainOrder(), other.mainOrder())
                                || isBefore(station.seoulOrder(), other.seoulOrder()));
    }

    private static boolean isBefore(Integer first, Integer second) {
        return first != null && second != null && first < second;
    }
}
