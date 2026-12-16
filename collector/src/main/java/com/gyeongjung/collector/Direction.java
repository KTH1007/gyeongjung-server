package com.gyeongjung.collector;

import java.util.Arrays;
import java.util.Optional;

// 어느 쪽이 상행인지 공식 정의를 찾지 못해 관측한 행선지로 이름을 붙였다.
public enum Direction {
    TOWARD_MUNSAN("0"),
    TOWARD_YONGMUN("1");

    private final String code;

    Direction(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static Optional<Direction> fromCode(String code) {
        return Arrays.stream(values()).filter(direction -> direction.code.equals(code)).findFirst();
    }
}
