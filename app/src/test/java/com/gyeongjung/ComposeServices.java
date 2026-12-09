package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

// docker-compose.yml의 서비스 정의를 읽는 시험 도우미다. 시험이 운영 설정을 복사해 두지 않고 compose에서 직접 읽어 어긋나지 않게 한다.
final class ComposeServices {

    private static final Pattern DEFAULT_VALUE = Pattern.compile("\\$\\{[A-Z_]+:-([^}]*)}");

    private ComposeServices() {}

    @SuppressWarnings("unchecked")
    static Map<String, Object> root() throws IOException {
        return new Yaml(new SafeConstructor(new LoaderOptions()))
                .load(Files.readString(RepositoryFiles.root().resolve("docker-compose.yml")));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> service(String name) throws IOException {
        Object service = ((Map<String, Object>) root().get("services")).get(name);
        assertThat(service).as("compose에 '%s' 서비스가 있어야 한다", name).isNotNull();
        return (Map<String, Object>) service;
    }

    @SuppressWarnings("unchecked")
    static List<String> strings(Map<String, Object> service, String key) {
        Object value = service.get(key);
        return value == null
                ? List.of()
                : ((List<Object>) value).stream().map(String::valueOf).toList();
    }

    // 환경변수를 주지 않은 운영의 기본 동작을 시험하려고 기본값으로 채운다.
    static String withDefaults(String value) {
        Matcher matcher = DEFAULT_VALUE.matcher(value);
        return matcher.replaceAll(match -> Matcher.quoteReplacement(match.group(1)));
    }
}
