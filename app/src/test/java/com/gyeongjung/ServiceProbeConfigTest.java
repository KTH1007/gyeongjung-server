package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

// MySQL과 nginx 멈춤 감시의 설정 파일(prometheus.yml의 수집 작업, blackbox.yml의 모듈)의 약속을 지킨다(#84).
class ServiceProbeConfigTest {

    @Test
    void Prometheus는_blackbox로_MySQL_포트에_연결되는지_수집한다() throws IOException {
        // given
        Map<String, Object> job = scrapeJob("mysql-probe");

        // when & then
        assertProbesThroughBlackbox(job, "tcp_connect", "mysql:3306");
    }

    @Test
    void Prometheus는_blackbox로_nginx의_80_포트_상태_확인_경로를_수집한다() throws IOException {
        // given: 443은 클라이언트 인증서를 요구해서(AOP_VERIFY=on) nginx가 살아 있어도 probe가 항상 실패한다
        Map<String, Object> job = scrapeJob("nginx-probe");

        // when & then
        assertProbesThroughBlackbox(job, "http_2xx", "http://nginx:80/healthz");
    }

    @Test
    void blackbox에_포트_연결과_HTTP_응답을_보는_모듈이_있다() throws IOException {
        // given
        Map<String, Object> modules = map(yaml("ops/prometheus/blackbox.yml").get("modules"));

        // when
        Map<String, Object> tcp = map(modules.get("tcp_connect"));
        Map<String, Object> http = map(modules.get("http_2xx"));

        // then
        assertThat(tcp).containsEntry("prober", "tcp");
        assertThat(http).containsEntry("prober", "http");
    }

    private static void assertProbesThroughBlackbox(
            Map<String, Object> job, String module, String target) {
        List<Map<String, Object>> targets = list(job.get("static_configs"));
        assertThat(job).containsEntry("metrics_path", "/probe");
        assertThat(map(job.get("params"))).containsEntry("module", List.of(module));
        assertThat(targets).hasSize(1);
        assertThat(targets.get(0)).containsEntry("targets", List.of(target));
        // 대상 주소는 blackbox에게 넘기는 인자가 되고 실제 요청은 blackbox로 간다. 하나라도 빠지면 Prometheus가 대상에 직접 접속한다.
        assertThat(list(job.get("relabel_configs")))
                .containsExactly(
                        Map.of(
                                "source_labels",
                                List.of("__address__"),
                                "target_label",
                                "__param_target"),
                        Map.of(
                                "source_labels",
                                List.of("__param_target"),
                                "target_label",
                                "instance"),
                        Map.of("target_label", "__address__", "replacement", "blackbox:9115"));
    }

    private static Map<String, Object> scrapeJob(String name) throws IOException {
        return list(yaml("ops/prometheus/prometheus.yml").get("scrape_configs")).stream()
                .filter(job -> name.equals(job.get("job_name")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("수집 작업이 없다: " + name));
    }

    private static Map<String, Object> yaml(String path) throws IOException {
        return new Yaml(new SafeConstructor(new LoaderOptions()))
                .load(Files.readString(RepositoryFiles.root().resolve(path)));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object value) {
        return (List<Map<String, Object>>) value;
    }
}
