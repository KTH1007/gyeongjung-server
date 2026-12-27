package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

class ComposeLocalOverlayTest {

    // DB 주소는 프로필 설정에만 있어서 프로필이 없으면 앱이 뜨지 못한다.
    @ParameterizedTest
    @ValueSource(strings = {"worker", "api"})
    void 로컬에서_앱은_local_프로필로_뜬다(String service) throws IOException {
        // given
        String local = Files.readString(RepositoryRoot.path().resolve("docker-compose.local.yml"));
        Map<String, Map<String, Map<String, Map<String, String>>>> compose = new Yaml().load(local);

        // when
        Map<String, Map<String, String>> settings = compose.get("services").get(service);

        // then
        assertThat(settings).isNotNull();
        assertThat(settings.get("environment")).containsEntry("SPRING_PROFILES_ACTIVE", "local");
    }
}
