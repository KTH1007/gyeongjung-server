package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.shared.MySqlContainerSupport;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;

// 운영의 api 컨테이너처럼 서울 키 없이 api 역할로 띄운다.
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
            "app.role=api",
            "seoul.source=live",
            "seoul.api.key=",
            "management.server.port=0",
            "logging.file.name=build/test-logs/gyeongjung.log"
        })
class ApiRoleIT extends MySqlContainerSupport {

    @Autowired ApplicationContext context;
    @LocalServerPort int port;
    @LocalManagementPort int managementPort;

    @Test
    void 수집기에서는_위치를_읽는_빈만_만든다() {
        // when
        List<String> collectorBeans = beansOf("collector");

        // then
        // 폴링이나 서울 호출이 api에도 생기면 복제본 수만큼 하루 호출 한도를 더 쓴다.
        assertThat(collectorBeans)
                .containsExactlyInAnyOrder("recentPositionsConfig", "recentPositions");
    }

    @Test
    void 통과_기록에서는_지연을_읽는_빈만_만든다() {
        // 기록이 api에도 생기면 복제본 수만큼 같은 일을 한다.
        assertThat(beansOf("passage"))
                .containsExactlyInAnyOrder("trainDelaysConfig", "trainDelays");
    }

    // 스모크의 주소가 틀리면 멀쩡한 배포도 되돌아간다.
    @Test
    void 배포_스모크가_부르는_주소는_메인_포트에서_모두_200이다() throws Exception {
        // given
        String smoke = Files.readString(RepositoryRoot.path().resolve("ops/smoke.sh"));
        List<String> paths =
                Pattern.compile("/api/v1/stations[^\\s\"]*")
                        .matcher(smoke)
                        .results()
                        .map(MatchResult::group)
                        .toList();
        assertThat(paths).hasSize(2);

        // when & then
        for (String path : paths) {
            assertThat(statusOf(port, path)).as(path).isEqualTo(200);
        }
    }

    @Test
    void 상태_확인은_관리_포트에만_있다() throws Exception {
        assertThat(statusOf(managementPort, "/actuator/health")).isEqualTo(200);
        assertThat(statusOf(port, "/actuator/health")).isEqualTo(404);
    }

    private List<String> beansOf(String module) {
        return Arrays.stream(context.getBeanDefinitionNames())
                .filter(name ->
                        context.getType(name).getName().startsWith("com.gyeongjung." + module))
                // 다른 시험이 쓰는 시험 전용 저장소다. 운영 코드에는 없다.
                .filter(name -> !name.endsWith("TestRepository"))
                .toList();
    }

    private static int statusOf(int port, String path) throws IOException, InterruptedException {
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpRequest request =
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build();
            return client.send(request, BodyHandlers.discarding()).statusCode();
        }
    }
}
