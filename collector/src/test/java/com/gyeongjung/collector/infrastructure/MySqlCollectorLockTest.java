package com.gyeongjung.collector.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.AbstractDataSource;

class MySqlCollectorLockTest {

    @Test
    void DB에_연결하지_못하면_예외_없이_얻지_못했다고_돌려준다() {
        // given
        MySqlCollectorLock lock = new MySqlCollectorLock(new UnreachableDataSource());

        // when
        boolean acquired = lock.tryAcquire();

        // then
        assertThat(acquired).isFalse();
    }

    // DB가 재시작 중이면 Hikari도 연결 대기 시간 뒤 SQLException을 던진다.
    private static final class UnreachableDataSource extends AbstractDataSource {

        @Override
        public Connection getConnection() throws SQLException {
            throw new SQLException("DB에 연결할 수 없다");
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            throw new SQLException("DB에 연결할 수 없다");
        }
    }
}
