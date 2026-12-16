package com.gyeongjung.collector.infrastructure;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Consumer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

// 저장 파일은 우리 형식이라 실제 응답 모양으로 다시 감싼다.
final class SeoulResponses {

    static final int FIXTURE_COUNT = 40;

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<String> FIXTURE = readFixture();

    private SeoulResponses() {}

    static String fromFixture(int index) {
        return fromFixture(index, rows -> {});
    }

    static String fromFixture(int index, Consumer<ArrayNode> changeRows) {
        ArrayNode rows = (ArrayNode) JSON.readTree(FIXTURE.get(index)).get("rows");
        changeRows.accept(rows);
        ObjectNode body = JSON.createObjectNode();
        body.putObject("errorMessage")
                .put("status", 200)
                .put("code", "INFO-000")
                .put("message", "정상 처리되었습니다.")
                .put("link", "")
                .put("developerMessage", "")
                .put("total", rows.size());
        body.set("realtimePositionList", rows);
        return JSON.writeValueAsString(body);
    }

    private static List<String> readFixture() {
        try (InputStream in =
                SeoulResponses.class.getResourceAsStream(
                        "/fixtures/seoul-position-2026-11-10.jsonl")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
