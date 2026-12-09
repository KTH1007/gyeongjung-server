package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;

// MySQL 드라이버(Connector/J)가 응답이 끊긴 연결을 어떻게 다루는지 확인한다(#65). 이슈는 "소켓 타임아웃 기본값이 무제한인 것으로 알지만 확인하지
// 않았다"고 적었다. 서버와 드라이버 사이에 응답을 삼키는 중계(proxy)를 끼워서 네트워크가 끊긴 상황을 만든다.
@Timeout(60)
class JdbcSocketTimeoutIT extends AbstractMySqlIT {

    @Autowired DataSource dataSource;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private StallableProxy proxy;

    @AfterEach
    void cleanUp() throws IOException {
        executor.shutdownNow();
        if (proxy != null) {
            proxy.close();
        }
    }

    @Test
    void 소켓_타임아웃이_없으면_응답이_끊긴_연결은_끝없이_기다린다() throws Exception {
        // given
        try (Connection connection = connect("")) {
            proxy.stall();

            // when
            Future<?> query =
                    executor.submit(() -> connection.createStatement().executeQuery("SELECT 1"));

            // then
            assertThatThrownBy(() -> query.get(3, TimeUnit.SECONDS))
                    .isInstanceOf(TimeoutException.class);
            proxy.close();
        }
    }

    @Test
    void 소켓_타임아웃을_주면_응답이_끊긴_연결은_그_시간에_실패한다() throws Exception {
        // given
        try (Connection connection = connect("&socketTimeout=1000")) {
            proxy.stall();

            // when
            long start = System.nanoTime();
            Future<?> query =
                    executor.submit(() -> connection.createStatement().executeQuery("SELECT 1"));
            Throwable thrown = catchThrowable(() -> query.get(6, TimeUnit.SECONDS));
            Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

            // then
            assertThat(thrown)
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(SQLException.class);
            assertThat(elapsed).isBetween(Duration.ofMillis(900), Duration.ofSeconds(4));
        }
    }

    private Connection connect(String extraParameters) throws Exception {
        HikariDataSource hikari = dataSource.unwrap(HikariDataSource.class);
        URI real = URI.create(hikari.getJdbcUrl().substring("jdbc:".length()));
        proxy = new StallableProxy(real.getHost(), real.getPort());
        String url =
                "jdbc:mysql://127.0.0.1:"
                        + proxy.port()
                        + real.getPath()
                        + "?allowPublicKeyRetrieval=true"
                        + extraParameters;
        return DriverManager.getConnection(url, hikari.getUsername(), hikari.getPassword());
    }

    private static final class StallableProxy implements AutoCloseable {
        private final ServerSocket server;
        private final String host;
        private final int port;
        private volatile boolean stalled;
        private final List<Socket> sockets = new CopyOnWriteArrayList<>();

        StallableProxy(String host, int port) throws IOException {
            this.server = new ServerSocket(0);
            this.host = host;
            this.port = port;
            Thread acceptor = new Thread(this::acceptLoop);
            acceptor.setDaemon(true);
            acceptor.start();
        }

        int port() {
            return server.getLocalPort();
        }

        void stall() {
            stalled = true;
        }

        private void acceptLoop() {
            try {
                while (!server.isClosed()) {
                    Socket client = server.accept();
                    Socket upstream = new Socket(host, port);
                    sockets.add(client);
                    sockets.add(upstream);
                    pipe(client, upstream, false);
                    pipe(upstream, client, true);
                }
            } catch (IOException closed) {
                // 시험이 끝나 중계를 닫았다
            }
        }

        private void pipe(Socket from, Socket to, boolean fromServer) {
            Thread thread =
                    new Thread(() -> {
                        try (InputStream in = from.getInputStream()) {
                            OutputStream out = to.getOutputStream();
                            byte[] buffer = new byte[8192];
                            int read;
                            while ((read = in.read(buffer)) >= 0) {
                                if (!(fromServer && stalled)) {
                                    out.write(buffer, 0, read);
                                    out.flush();
                                }
                            }
                        } catch (IOException closed) {
                            // 한쪽이 닫히면 끝낸다
                        }
                    });
            thread.setDaemon(true);
            thread.start();
        }

        @Override
        public void close() throws IOException {
            server.close();
            // 읽기에서 멈춘 연결도 끊어야 그 스레드가 풀려 connection.close()가 막히지 않는다.
            for (Socket socket : sockets) {
                socket.close();
            }
        }
    }
}
