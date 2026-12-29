package com.gyeongjung.schedule;

// 시각은 운행일 0시부터 센 초다. 00:17에 오는 열차는 24:17로 세서 자정을 넘어도 앞뒤가 뒤집히지 않는다.
// 시발역은 도착이, 종착역은 출발이 null이다.
public record ScheduledStop(Integer arrivalSeconds, Integer departureSeconds) {

    public ScheduledStop {
        if (arrivalSeconds == null && departureSeconds == null) {
            throw new IllegalArgumentException("도착과 출발 시각이 모두 없다");
        }
    }
}
