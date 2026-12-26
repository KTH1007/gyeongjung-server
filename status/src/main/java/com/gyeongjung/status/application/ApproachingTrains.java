package com.gyeongjung.status.application;

import com.gyeongjung.station.LineDirection;
import com.gyeongjung.station.Station;
import java.util.List;

public record ApproachingTrains(
        Station station,
        LineDirection direction,
        CollectionState collection,
        List<ApproachingTrain> trains) {}
