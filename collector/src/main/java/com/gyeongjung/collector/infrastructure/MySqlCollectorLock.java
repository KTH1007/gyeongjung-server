package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.collector.application.port.out.CollectorLock;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

// GET_LOCK은 연결에 묶여서, 잠금을 쥔 동안 풀에서 빌린 연결 하나를 돌려주지 않고 들고 있는다.
@Slf4j
@RequiredArgsConstructor
public class MySqlCollectorLock implements CollectorLock {

    private static final String NAME = "gyeongjung-collector";
    private static final String GET_LOCK = "select GET_LOCK('" + NAME + "', 0)";
    private static final String STILL_MINE =
            "select IS_USED_LOCK('" + NAME + "') = CONNECTION_ID()";
    private static final String RELEASE_LOCK = "select RELEASE_LOCK('" + NAME + "')";

    private final DataSource dataSource;
    private Connection connection;

    @Override
    public synchronized boolean tryAcquire() {
        // 같은 연결에서 GET_LOCK을 또 부르면 횟수가 쌓여 한 번 놓아도 안 풀려서, 쥐고 있으면 확인만 한다.
        if (connection != null && stillMine()) {
            return true;
        }
        try {
            connection = dataSource.getConnection();
            if (queryFlag(connection, GET_LOCK)) {
                return true;
            }
        } catch (SQLException e) {
            log.warn("수집 잠금을 얻다가 실패했다", e);
        }
        closeConnection();
        return false;
    }

    @Override
    public synchronized void release() {
        if (connection == null) {
            return;
        }
        try {
            queryFlag(connection, RELEASE_LOCK);
        } catch (SQLException e) {
            log.warn("수집 잠금을 놓다가 실패했다", e);
        }
        closeConnection();
    }

    private boolean stillMine() {
        try {
            if (queryFlag(connection, STILL_MINE)) {
                return true;
            }
            log.warn("수집 잠금을 잃었다");
        } catch (SQLException e) {
            log.warn("수집 잠금 연결이 끊겼다", e);
        }
        closeConnection();
        return false;
    }

    // MySQL 잠금 함수는 1(성공), 0(실패), NULL(오류)을 돌려준다.
    private static boolean queryFlag(Connection conn, String sql) throws SQLException {
        try (Statement statement = conn.createStatement();
                ResultSet rs = statement.executeQuery(sql)) {
            return rs.next() && rs.getInt(1) == 1;
        }
    }

    private void closeConnection() {
        // 연결을 빌리다 실패하면 닫을 연결이 없다.
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException e) {
            log.debug("잠금 연결을 닫다가 실패했다", e);
        }
        connection = null;
    }
}
