package com.gyeongjung.status.application;

import com.gyeongjung.shared.ErrorCode;
import org.springframework.http.HttpStatus;

public enum StationErrorCode implements ErrorCode {
    STATION_NOT_FOUND(HttpStatus.NOT_FOUND);

    private final HttpStatus status;

    StationErrorCode(HttpStatus status) {
        this.status = status;
    }

    @Override
    public HttpStatus status() {
        return status;
    }

    @Override
    public String code() {
        return name();
    }
}
