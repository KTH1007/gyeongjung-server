package com.gyeongjung.collector;

import java.util.Arrays;
import java.util.Optional;

public enum TrainStatus {
    ENTERING("0"),
    ARRIVED("1");

    private final String code;

    TrainStatus(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static Optional<TrainStatus> fromCode(String code) {
        return Arrays.stream(values()).filter(status -> status.code.equals(code)).findFirst();
    }
}
