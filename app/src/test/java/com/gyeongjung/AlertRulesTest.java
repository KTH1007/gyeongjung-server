package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

// Grafana 알림 규칙 파일의 약속을 지킨다. 규칙을 실제로 평가해 발화시키는 확인은 Grafana를 띄워야 해서 따로 한다.
class AlertRulesTest {

    @Test
    void 호스트_메모리_규칙은_가용_메모리_10퍼센트_미만이_5분_이어지면_발화한다() throws IOException {
        // given
        Map<String, Object> rule = ruleByUid("host-memory-low");

        // when
        String query = ((String) model(rule, "A").get("expr")).replaceAll("\\s+", " ").trim();
        Map<String, Object> evaluator = evaluator(rule, "C");

        // then
        assertThat(rule).containsEntry("for", "5m");
        // 100을 곱한 비율(%)이어야 임계 10과 단위가 맞다. 일부만 확인하면 100을 빼거나 분자와 분모를 바꿔도 통과한다.
        assertThat(query)
                .isEqualTo("100 * node_memory_MemAvailable_bytes / node_memory_MemTotal_bytes");
        assertThat(evaluator).containsEntry("type", "lt").containsEntry("params", List.of(10));
    }

    @Test
    void 서버_인증서_규칙은_만료까지_14일_미만이면_발화하고_지표가_없어도_알린다() throws IOException {
        // given
        Map<String, Object> rule = ruleByUid("tls-cert-expiry");

        // when
        String query = ((String) model(rule, "A").get("expr")).replaceAll("\\s+", " ").trim();
        Map<String, Object> evaluator = evaluator(rule, "C");

        // then: Let's Encrypt는 만료 약 30일 전부터 갱신하므로 14일 미만이면 갱신이 2주 넘게 실패한 것이다.
        // 지표가 아예 없으면(nginx나 blackbox가 안 돎) 이 규칙이 유일한 안전망이라 알려야 한다. -9999는 "지표 없음" 표식이다.
        // 식 전체를 비교한다. 일부만 보면 `- time()`을 빼거나 min을 max로 바꿔도 통과하는데, 남은 일수를 제대로 못 구하면
        // 만료 임박을 못 잡는다(#64 리뷰).
        assertThat(query)
                .isEqualTo(
                        "(min(probe_ssl_earliest_cert_expiry{job=\"tls-expiry\"}) - time()) / 86400"
                                + " or on() vector(-9999)");
        assertThat(evaluator).containsEntry("type", "lt").containsEntry("params", List.of(14));
        assertThat(rule).containsEntry("noDataState", "Alerting");
        assertThat(summary(rule)).contains("-9000");
    }

    @Test
    void 방문자용_인증서_규칙은_공개_주소의_만료까지_10일_미만이면_발화하고_지표가_없어도_알린다() throws IOException {
        // given
        Map<String, Object> rule = ruleByUid("edge-tls-cert-expiry");

        // when
        String query = ((String) model(rule, "A").get("expr")).replaceAll("\\s+", " ").trim();
        Map<String, Object> evaluator = evaluator(rule, "C");

        // then: Cloudflare는 만료 약 30일 전부터 갱신을 시도하므로 10일 미만이면 갱신이 3주 가까이 실패한 것이다.
        // 서버 인증서 규칙과 다른 수집 작업(edge-tls-expiry)을 봐야 하고, 지표가 없어도(blackbox가 안 돌거나
        // 서버에서 공개 주소로 못 나감) 알려야 한다. -9999는 "지표 없음" 표식이다.
        // 식 전체를 비교한다(위와 같은 이유, #64 리뷰). 수집 작업 이름(edge-tls-expiry)도 이 식에 들어 있다.
        assertThat(query)
                .isEqualTo(
                        "(min(probe_ssl_earliest_cert_expiry{job=\"edge-tls-expiry\"}) - time()) / 86400"
                                + " or on() vector(-9999)");
        assertThat(evaluator).containsEntry("type", "lt").containsEntry("params", List.of(10));
        assertThat(rule).containsEntry("noDataState", "Alerting");
        assertThat(summary(rule)).contains("-9000");
    }

    @Test
    void MySQL_멈춤_규칙은_포트_연결_실패가_2분_이어지면_발화한다() throws IOException {
        // given
        Map<String, Object> rule = ruleByUid("mysql-down");

        // when & then
        assertFiresWhenProbeFailsForTwoMinutes(rule, "mysql-probe");
    }

    @Test
    void nginx_멈춤_규칙은_상태_확인_실패가_2분_이어지면_발화한다() throws IOException {
        // given
        Map<String, Object> rule = ruleByUid("nginx-down");

        // when & then
        assertFiresWhenProbeFailsForTwoMinutes(rule, "nginx-probe");
    }

    // 하나만 죽은 api는 수집 대상에서 빠져 up이 0이 되지 않는다. 그래서 살아 있는 개수를 센다.
    @Test
    void api_부족_규칙은_살아_있는_api가_복제본_수보다_적은_상태가_2분_이어지면_발화한다() throws IOException {
        // given
        Map<String, Object> rule = ruleByUid("api-replicas-low");

        // when & then
        assertThat(model(rule, "A"))
                .containsEntry("expr", "count(up{job=\"api\"} == 1) or on() vector(0)");
        assertThat(evaluator(rule, "C"))
                .containsEntry("type", "lt")
                .containsEntry("params", List.of(apiReplicas()));
        assertThat(rule).containsEntry("for", "2m");
    }

    @Test
    void 타깃_다운_규칙은_api를_보지_않는다() throws IOException {
        // given
        Map<String, Object> rule = ruleByUid("target-down");

        // when & then
        // api는 위 규칙이 맡는다. 둘 다 보면 api가 모두 죽었을 때 알림이 겹친다.
        assertThat(model(rule, "A")).containsEntry("expr", "up{job!=\"api\"}");
    }

    @Test
    void 재시작_규칙은_worker는_1번부터_api는_2번부터_발화한다() throws IOException {
        // given
        Map<String, Object> rule = ruleByUid("process-restarted");

        // when & then
        // 배포로 새로 뜬 api가 옛 api의 주소를 물려받으면 1번 재시작한 것으로 보인다.
        assertThat(model(rule, "A"))
                .containsEntry(
                        "expr",
                        "changes(process_start_time_seconds{job=\"worker\"}[10m])"
                                + " or changes(process_start_time_seconds{job=\"api\"}[10m]) > 1");
        assertThat(evaluator(rule, "C"))
                .containsEntry("type", "gt")
                .containsEntry("params", List.of(0));
    }

    @Test
    void 힙_규칙은_worker와_api를_프로세스마다_따로_계산한다() throws IOException {
        // given
        Map<String, Object> rule = ruleByUid("jvm-heap-high");

        // when & then
        // 모두 더해서 나누면 하나가 꽉 차도 나머지에 묻혀 85%를 넘지 않는다.
        assertThat(model(rule, "A"))
                .containsEntry(
                        "expr",
                        "100 * sum by (job, instance) (jvm_memory_used_bytes{job=~\"worker|api\",area=\"heap\"})"
                                + " / sum by (job, instance) (jvm_memory_max_bytes{job=~\"worker|api\",area=\"heap\"} > 0)");
    }

    @Test
    void DB_커넥션_풀_규칙은_worker와_api를_함께_본다() throws IOException {
        // given
        Map<String, Object> rule = ruleByUid("hikari-pool-high");

        // when & then
        assertThat(model(rule, "A"))
                .containsEntry(
                        "expr",
                        "100 * hikaricp_connections_active{job=~\"worker|api\"}"
                                + " / hikaricp_connections_max{job=~\"worker|api\"}");
    }

    // noDataState가 OK이면 값이 없을 때 알림이 만들어지지 않아 요약을 그릴 일이 없다. 그 외 상태에서
    // 값이 없는데 $values.B.Value를 그대로 쓰면 %!f(<nil>)가 찍힌다 (#34).
    @Test
    void 값이_없을_때도_알리는_규칙의_요약은_값이_있는지_먼저_분기한다() throws IOException {
        // given
        List<Map<String, Object>> rules = rules();

        // when
        List<Object> unguarded =
                rules.stream()
                        .filter(rule -> !"OK".equals(rule.get("noDataState")))
                        .filter(rule -> summary(rule).contains("$values.B.Value"))
                        .filter(rule -> !summary(rule).contains("{{ if $values.B }}"))
                        .map(rule -> rule.get("uid"))
                        .toList();

        // then
        assertThat(unguarded).isEmpty();
    }

    @Test
    void 규칙_uid는_겹치지_않는다() throws IOException {
        // given
        List<Object> uids = rules().stream().map(rule -> rule.get("uid")).toList();

        // when & then
        assertThat(uids).doesNotHaveDuplicates();
    }

    // 배포 때 컨테이너가 다시 만들어지는 동안의 짧은 실패로 울리지 않으려면 2분이 지켜져야 한다(#84).
    private static void assertFiresWhenProbeFailsForTwoMinutes(
            Map<String, Object> rule, String job) {
        assertThat(model(rule, "A")).containsEntry("expr", "probe_success{job=\"" + job + "\"}");
        assertThat(evaluator(rule, "C"))
                .containsEntry("type", "lt")
                .containsEntry("params", List.of(1));
        assertThat(rule).containsEntry("for", "2m");
        // blackbox가 멈추면 값이 없어진다. 그 경우는 타깃 다운이 알리므로 MySQL이나 nginx가 멈췄다고 잘못 알리지 않는다.
        assertThat(rule).containsEntry("noDataState", "OK");
    }

    @SuppressWarnings("unchecked")
    private static Object apiReplicas() throws IOException {
        Map<String, Object> compose =
                new Yaml(new SafeConstructor(new LoaderOptions()))
                        .load(
                                Files.readString(
                                        RepositoryRoot.path().resolve("docker-compose.yml")));
        Map<String, Object> services = (Map<String, Object>) compose.get("services");
        Map<String, Object> api = (Map<String, Object>) services.get("api");
        return ((Map<String, Object>) api.get("deploy")).get("replicas");
    }

    private static Map<String, Object> ruleByUid(String uid) throws IOException {
        return rules().stream()
                .filter(rule -> uid.equals(rule.get("uid")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("규칙이 없다: " + uid));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> model(Map<String, Object> rule, String refId) {
        List<Map<String, Object>> data = (List<Map<String, Object>>) rule.get("data");
        Map<String, Object> query =
                data.stream().filter(d -> refId.equals(d.get("refId"))).findFirst().orElseThrow();
        return (Map<String, Object>) query.get("model");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> evaluator(Map<String, Object> rule, String refId) {
        List<Map<String, Object>> conditions =
                (List<Map<String, Object>>) model(rule, refId).get("conditions");
        return (Map<String, Object>) conditions.get(0).get("evaluator");
    }

    @SuppressWarnings("unchecked")
    private static String summary(Map<String, Object> rule) {
        return (String) ((Map<String, Object>) rule.get("annotations")).get("summary");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rules() throws IOException {
        Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
        Map<String, Object> root =
                yaml.load(
                        Files.readString(
                                RepositoryRoot.path().resolve("ops/grafana/alerting/rules.yml")));
        List<Map<String, Object>> rules = new ArrayList<>();
        for (Map<String, Object> group : (List<Map<String, Object>>) root.get("groups")) {
            rules.addAll((List<Map<String, Object>>) group.get("rules"));
        }
        return rules;
    }
}
