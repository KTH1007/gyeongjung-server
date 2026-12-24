package com.gyeongjung.station;

public record Approach(
        Station current, Station destination, LineDirection direction, int stopsAway) {}
