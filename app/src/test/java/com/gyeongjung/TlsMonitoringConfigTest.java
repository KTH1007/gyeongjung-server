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

// 서버 인증서 만료 감시의 설정 파일(prometheus.yml의 수집 작업, blackbox.yml의 모듈)의 약속을 지킨다.
// 실제로 만료일이 읽히는지는 ops/nginx/test/verify.sh가 진짜 blackbox_exporter로 확인한다.
class TlsMonitoringConfigTest {

    @Test
    void Prometheus는_blackbox로_nginx가_내주는_인증서의_만료일을_수집한다() throws IOException {
        // given
        Map<String, Object> job = scrapeJob("tls-expiry");

        // when
        Map<String, Object> params = map(job.get("params"));
        List<Map<String, Object>> targets = list(job.get("static_configs"));
        List<Map<String, Object>> relabels = list(job.get("relabel_configs"));

        // then
        assertThat(job).containsEntry("metrics_path", "/probe");
        assertThat(params).containsEntry("module", List.of("tls_expiry"));
        assertThat(targets.get(0)).containsEntry("targets", List.of("https://nginx:443/healthz"));
        // 수집 대상 주소는 blackbox에게 넘기는 인자가 되고, 실제 요청은 blackbox_exporter로 간다
        assertThat(relabels)
                .anySatisfy(relabel ->
                        assertThat(relabel)
                                .containsEntry("target_label", "__address__")
                                .containsEntry("replacement", "blackbox:9115"));
        assertThat(relabels)
                .anySatisfy(relabel ->
                        assertThat(relabel)
                                .containsEntry("source_labels", List.of("__address__"))
                                .containsEntry("target_label", "__param_target"));
    }

    @Test
    void Prometheus는_방문자가_받는_공개_주소의_인증서도_같은_blackbox_모듈로_1분마다_수집한다() throws IOException {
        // given: 방문자가 보는 인증서는 Cloudflare가 내주므로 서버 안 nginx가 아니라 공개 주소로 읽어야 한다(#39)
        Map<String, Object> job = scrapeJob("edge-tls-expiry");

        // when
        Map<String, Object> params = map(job.get("params"));
        List<Map<String, Object>> targets = list(job.get("static_configs"));
        List<Map<String, Object>> relabels = list(job.get("relabel_configs"));

        // then
        assertThat(job)
                .containsEntry("metrics_path", "/probe")
                .containsEntry("scrape_interval", "1m");
        assertThat(params).containsEntry("module", List.of("tls_expiry"));
        assertThat(targets.get(0))
                .containsEntry("targets", List.of("https://api.gyeongjung.dpdns.org/healthz"));
        assertThat(relabels)
                .anySatisfy(relabel ->
                        assertThat(relabel)
                                .containsEntry("target_label", "__address__")
                                .containsEntry("replacement", "blackbox:9115"));
        assertThat(relabels)
                .anySatisfy(relabel ->
                        assertThat(relabel)
                                .containsEntry("source_labels", List.of("__address__"))
                                .containsEntry("target_label", "__param_target"));
    }

    @Test
    void 만료_수집은_1분마다_한다() throws IOException {
        // given: 수집이 5분보다 드물면 지표가 오래돼(staleness) 규칙이 값 없음으로 보고 알림을 오발한다
        Map<String, Object> job = scrapeJob("tls-expiry");

        // then
        assertThat(job).containsEntry("scrape_interval", "1m");
    }

    @Test
    void blackbox_모듈은_https가_아니면_실패하고_자체_서명_인증서도_만료일을_읽는다() throws IOException {
        // given
        Map<String, Object> config =
                new Yaml(new SafeConstructor(new LoaderOptions()))
                        .load(
                                Files.readString(
                                        RepositoryFiles.root()
                                                .resolve("ops/prometheus/blackbox.yml")));

        // when
        Map<String, Object> module = map(map(config.get("modules")).get("tls_expiry"));
        Map<String, Object> http = map(module.get("http"));

        // then: 만료일만 읽는 모듈이다. 이름과 체인 검증은 Cloudflare Full (strict)가 하고, 검증을 켜면 신뢰받지 못하는
        // 인증서(스테이징, 시험용)에서는 응답이 없어 만료 지표 자체가 사라진다
        assertThat(module).containsEntry("prober", "http");
        assertThat(http).containsEntry("fail_if_not_ssl", true);
        assertThat(map(http.get("tls_config"))).containsEntry("insecure_skip_verify", true);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> scrapeJob(String name) throws IOException {
        Map<String, Object> config =
                new Yaml(new SafeConstructor(new LoaderOptions()))
                        .load(
                                Files.readString(
                                        RepositoryFiles.root()
                                                .resolve("ops/prometheus/prometheus.yml")));
        return ((List<Map<String, Object>>) config.get("scrape_configs"))
                .stream()
                        .filter(job -> name.equals(job.get("job_name")))
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("수집 작업이 없다: " + name));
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
