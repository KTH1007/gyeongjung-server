package com.gyeongjung.status.application;

import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.station.Approach;

public record ApproachingTrain(PositionEvent position, Approach approach) {}
