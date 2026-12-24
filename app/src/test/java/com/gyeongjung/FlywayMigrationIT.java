package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfoService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.jdbc.core.JdbcTemplate;

class FlywayMigrationIT extends AbstractMySqlIT {

    private static final String EMPTY_DATABASE = "flyway_together";

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired JdbcConnectionDetails connection;

    @Test
    void 마이그레이션이_세_테이블을_만든다() {
        // given
        String sql =
                "select table_name from information_schema.tables where table_schema = database()";

        // when
        List<String> tables = jdbcTemplate.queryForList(sql, String.class);

        // then
        assertThat(tables).contains("raw_position_event", "collection_gap", "api_call_ledger");
    }

    // worker와 api 둘이 함께 뜨면 저마다 마이그레이션을 실행한다.
    @Test
    void 셋이_동시에_떠도_마이그레이션은_한_번씩만_적용된다() throws Exception {
        // given
        int starting = 3;
        CyclicBarrier together = new CyclicBarrier(starting);
        Callable<Integer> start =
                () -> {
                    Flyway flyway = flywayOnEmptyDatabase();
                    together.await();
                    return flyway.migrate().migrationsExecuted;
                };

        try (ExecutorService instances = Executors.newFixedThreadPool(starting)) {
            // when
            int applied = 0;
            for (Future<Integer> done : instances.invokeAll(Collections.nCopies(starting, start))) {
                applied += done.get();
            }

            // then
            MigrationInfoService info = flywayOnEmptyDatabase().info();
            assertThat(applied).isPositive().isEqualTo(info.applied().length);
            assertThat(info.pending()).isEmpty();
        }
    }

    // 다른 시험이 쓰는 DB는 이미 적용이 끝나 있어서 같은 컨테이너에 빈 DB를 따로 만든다. 앱 계정은 DB를 만들 권한이 없다.
    private Flyway flywayOnEmptyDatabase() {
        String url = connection.getJdbcUrl().replaceFirst("/test\\b.*", "/" + EMPTY_DATABASE);
        return Flyway.configure()
                .dataSource(
                        url + "?createDatabaseIfNotExist=true", "root", connection.getPassword())
                .load();
    }
}
