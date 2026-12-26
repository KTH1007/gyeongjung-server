package com.gyeongjung.status.web;

import com.gyeongjung.shared.ApiResponse;
import com.gyeongjung.station.LineDirection;
import com.gyeongjung.station.StationLine;
import com.gyeongjung.status.application.ApproachingTrainsQuery;
import java.time.Duration;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/stations")
@RequiredArgsConstructor
class StationController {

    private static final CacheControl STATIONS_CACHE =
            CacheControl.maxAge(Duration.ofHours(1)).cachePublic();
    // 수집이 60~90초 간격이라 15초 늦어도 보이는 위치는 거의 같다.
    private static final Duration TRAINS_MAX_AGE = Duration.ofSeconds(15);
    private static final CacheControl TRAINS_CACHE =
            CacheControl.maxAge(TRAINS_MAX_AGE).cachePublic();

    private final StationLine line;
    private final ApproachingTrainsQuery query;

    @GetMapping
    ResponseEntity<ApiResponse<List<StationResponse>>> stations() {
        List<StationResponse> stations =
                line.stations().stream().map(station -> StationResponse.of(station, line)).toList();
        return ResponseEntity.ok().cacheControl(STATIONS_CACHE).body(ApiResponse.of(stations));
    }

    @GetMapping("/{code}/trains")
    ResponseEntity<ApiResponse<ApproachingTrainsResponse>> trains(
            @PathVariable String code, @RequestParam LineDirection direction) {
        ApproachingTrainsResponse response =
                ApproachingTrainsResponse.from(query.find(code, direction));
        return ResponseEntity.ok().cacheControl(TRAINS_CACHE).body(ApiResponse.of(response));
    }
}
