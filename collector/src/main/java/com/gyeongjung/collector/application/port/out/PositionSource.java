package com.gyeongjung.collector.application.port.out;

public interface PositionSource {

    PositionSnapshot fetch();
}
