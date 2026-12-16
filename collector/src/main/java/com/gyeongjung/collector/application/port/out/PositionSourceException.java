package com.gyeongjung.collector.application.port.out;

import lombok.Getter;

@Getter
public class PositionSourceException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public enum Kind {
        TRANSPORT,
        API_ERROR,
        MALFORMED
    }

    private final Kind kind;
    private final String apiCode;

    private PositionSourceException(Kind kind, String apiCode, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
        this.apiCode = apiCode;
    }

    public static PositionSourceException transport(String message, Throwable cause) {
        return new PositionSourceException(Kind.TRANSPORT, null, message, cause);
    }

    public static PositionSourceException apiError(String apiCode, String message) {
        return new PositionSourceException(Kind.API_ERROR, apiCode, message, null);
    }

    public static PositionSourceException malformed(String message, Throwable cause) {
        return new PositionSourceException(Kind.MALFORMED, null, message, cause);
    }
}
