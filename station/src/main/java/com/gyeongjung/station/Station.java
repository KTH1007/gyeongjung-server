package com.gyeongjung.station;

// 순서는 문산 쪽에서 1부터 센다. 그 노선에 없는 역은 순서가 null이고, 서울 API에 나온 적이 없는 도라산은 seoulId가 null이다.
public record Station(
        String code,
        String seoulId,
        String name,
        Integer mainOrder,
        Integer seoulOrder,
        boolean observable) {}
