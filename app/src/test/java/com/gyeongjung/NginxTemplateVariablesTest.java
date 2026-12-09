package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

// nginx 설정 템플릿이 쓰는 변수, compose가 nginx에 넘기는 환경변수, 클라이언트 인증서 확인(Authenticated Origin Pulls, #39) 설정이
// 서로 맞는지 지킨다.
// CI는 진짜 nginx를 띄우는 ops/nginx/test/verify.sh를 돌리지 않는다. 그래서 설정이 어긋나 nginx가 못 뜨는 실수(채워지지 않은 ${변수}가
// 그대로
// 남는 경우 등)는 여기서 정적으로 막고, 실제 동작은 verify.sh가 확인한다.
class NginxTemplateVariablesTest {

    private static final String CA_PATH_IN_CONTAINER = "/etc/nginx/origin-pull-ca.pem";
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{([A-Z][A-Z0-9_]*)}");

    @Test
    void 템플릿이_쓰는_모든_변수는_compose가_nginx에_넘기고_envsubst_필터를_통과한다() throws IOException {
        // given
        Set<String> used = templateVariables();
        Map<String, Object> environment = nginxEnvironment();
        Pattern filter = Pattern.compile((String) environment.get("NGINX_ENVSUBST_FILTER"));

        // when
        List<String> notPassed =
                used.stream().filter(name -> !environment.containsKey(name)).toList();
        List<String> filteredOut =
                used.stream().filter(name -> !filter.matcher(name).find()).toList();

        // then
        // 변수를 하나도 못 찾았으면 아래 비교가 아무것도 보지 않은 것이다. 한도와 클라이언트 인증 모드는 반드시 포함된다.
        assertThat(used).contains("LIMIT_WRITE_RATE", "LIMIT_CONN_TOTAL", "AOP_VERIFY");
        // 환경변수로 넘기지 않으면 compose가 컨테이너에 값을 주지 않아 ${변수}가 빈 값으로 바뀐다.
        assertThat(notPassed).isEmpty();
        // 필터에 걸리지 않으면 envsubst가 그 변수를 건드리지 않아 설정에 ${변수}가 글자 그대로 남고 nginx가 뜨지 않는다.
        assertThat(filteredOut).isEmpty();
    }

    @Test
    void 클라이언트_인증_모드는_환경변수로_정하고_기본은_on이다() throws IOException {
        // when
        String template = template();

        // then
        assertThat(template).contains("ssl_verify_client ${AOP_VERIFY};");
        // 2단계(2026-12-08 서버에서 optional로 Cloudflare 경유 요청이 모두 SUCCESS인 것을 확인한 뒤 올림): 인증서가 없거나 믿는 CA의
        // 것이 아니면
        // 거절한다. 서버 .env의 AOP_VERIFY로 덮어쓸 수 있다(문제가 생기면 off).
        assertThat(nginxEnvironment()).containsEntry("AOP_VERIFY", "${AOP_VERIFY:-on}");
    }

    @Test
    void 클라이언트_인증서를_믿는_CA는_읽기_전용으로_마운트하고_설정이_그_경로를_가리킨다() throws IOException {
        // when
        String template = template();

        // then
        assertThat(template).contains("ssl_client_certificate " + CA_PATH_IN_CONTAINER + ";");
        // 컨테이너가 CA 파일을 고칠 수 없어야 한다. 믿는 CA가 바뀌면 누구의 인증서든 받을 수 있다.
        assertThat(nginxVolumes())
                .contains("./ops/nginx/origin-pull-ca.pem:" + CA_PATH_IN_CONTAINER + ":ro");
    }

    @Test
    void 접근_로그에_클라이언트_인증_결과와_인증서_남은_일수가_남는다() throws IOException {
        // given
        String conf = Files.readString(RepositoryFiles.root().resolve("ops/nginx/nginx.conf"));

        // when
        String logFormat =
                conf.lines()
                        .filter(line -> line.contains("log_format main"))
                        .findFirst()
                        .orElse("");

        // then
        // cv: SUCCESS, NONE(인증서 없음), FAILED:이유. optional로 켤 때 Cloudflare 경유 요청이 모두 SUCCESS인지 이
        // 값으로 확인한다.
        assertThat(logFormat).contains("cv=$ssl_client_verify");
        // cvr: Cloudflare가 실제로 내미는 클라이언트 인증서의 남은 일수. Cloudflare의 만료 알림과 별개로 서버에서도 이 값으로 확인한다.
        assertThat(logFormat).contains("cvr=$ssl_client_v_remain");
    }

    private static Set<String> templateVariables() throws IOException {
        Set<String> names = new TreeSet<>();
        Matcher matcher = VARIABLE.matcher(template());
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    private static String template() throws IOException {
        return Files.readString(
                RepositoryFiles.root().resolve("ops/nginx/templates/default.conf.template"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> nginxEnvironment() throws IOException {
        return (Map<String, Object>) nginxService().get("environment");
    }

    @SuppressWarnings("unchecked")
    private static List<String> nginxVolumes() throws IOException {
        return (List<String>) nginxService().get("volumes");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> nginxService() throws IOException {
        Map<String, Object> root =
                new Yaml(new SafeConstructor(new LoaderOptions()))
                        .load(
                                Files.readString(
                                        RepositoryFiles.root().resolve("docker-compose.yml")));
        return (Map<String, Object>) ((Map<String, Object>) root.get("services")).get("nginx");
    }
}
