package com.gyeongjung.status.web;

import com.gyeongjung.shared.ApiResponse;
import com.gyeongjung.station.LineDirection;
import com.gyeongjung.station.StationLine;
import com.gyeongjung.status.application.ApproachingTrainsQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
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

    @Operation(
            summary = "역 목록",
            description = "경의중앙선 58개 역을 본선(도라산에서 지평), 서울 지선(신촌, 서울) 순서로 준다. 1시간 동안 캐시된다.")
    @GetMapping
    ResponseEntity<ApiResponse<List<StationResponse>>> stations() {
        List<StationResponse> stations =
                line.stations().stream().map(station -> StationResponse.of(station, line)).toList();
        return ResponseEntity.ok().cacheControl(STATIONS_CACHE).body(ApiResponse.of(stations));
    }

    @Operation(
            summary = "역으로 다가오는 열차",
            description =
                    """
                    가까운 열차부터 준다. 최대 15초 동안 캐시되므로 더 자주 불러도 같은 응답이 온다.

                    오류 응답의 `code`:
                    - 400 `INVALID_REQUEST`: 방면이 없거나 잘못됐거나, 이 역에서 갈 수 없는 방면
                    - 404 `STATION_NOT_FOUND`: 없는 역 코드
                    """)
    @GetMapping("/{code}/trains")
    ResponseEntity<ApiResponse<ApproachingTrainsResponse>> trains(
            @Parameter(description = "역 목록의 `code`", example = "K312") @PathVariable String code,
            @Parameter(description = "역 목록에서 그 역의 `directions`에 있는 값", example = "YONGMUN")
                    @RequestParam
                    LineDirection direction) {
        ApproachingTrainsResponse response =
                ApproachingTrainsResponse.from(query.find(code, direction));
        return ResponseEntity.ok().cacheControl(TRAINS_CACHE).body(ApiResponse.of(response));
    }
}
