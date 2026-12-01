package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

// 시험이 고른 "빈" 포트를 다른 프로세스가 먼저 쓰면 사전 점검 시험이 가끔 실패했다(E-015). 그 틈을 줄이는 도우미의 약속을 지킨다.
// 이 도우미가 멈추면 다른 시험이 CI에서 조용히 멈추므로 시간 제한을 건다. 같은 스레드의 제한은 멈춘 반복문을 못 끊어서(변이 시험에서 확인) 별도 스레드로 건다.
@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class FreePortTest {

    // 리눅스는 32768번부터, 맥은 49152번부터를 임시 포트로 나눠 준다. 같은 빌드의 다른 시험, 컨테이너의 포트 매핑,
    // 나가는 연결이 그 범위를 쓰기 때문에 거기서 고른 번호는 소켓을 닫은 뒤 다른 프로세스가 잡을 수 있다.
    private static final int LOWEST_EPHEMERAL_PORT = 32_768;
    private static final int FIRST_UNPRIVILEGED_PORT = 1_024;
    private static final InetAddress LOOPBACK = loopback();

    @Test
    void 고른_포트는_운영체제가_임시로_나눠_주는_범위_밖이다() {
        // when
        List<Integer> ports = IntStream.range(0, 200).mapToObj(i -> FreePort.pick()).toList();

        // then
        assertThat(ports)
                .allSatisfy(port ->
                        assertThat(port)
                                .isBetween(FIRST_UNPRIVILEGED_PORT, LOWEST_EPHEMERAL_PORT - 1));
    }

    @Test
    void 이미_누가_듣고_있는_후보는_건너뛰고_다음_후보를_고른다() throws IOException {
        // given: 누군가 듣고 있는 포트가 먼저 후보로 나오고, 그다음에 비어 있는 포트가 나온다
        int free = FreePort.pick();
        try (ServerSocket busy = new ServerSocket(0, 1, LOOPBACK)) {
            IntSupplier candidates = sequence(busy.getLocalPort(), free);

            // when
            int picked = FreePort.pick(candidates);

            // then
            assertThat(picked).isEqualTo(free);
        }
    }

    @Test
    void 고른_포트에_연결하면_거절된다() {
        // given
        int port = FreePort.pick();

        // when
        Throwable connect =
                org.assertj.core.api.Assertions.catchThrowable(() -> {
                    try (Socket socket = new Socket()) {
                        socket.connect(new InetSocketAddress(LOOPBACK, port), 500);
                    }
                });

        // then
        assertThat(connect).isInstanceOf(ConnectException.class);
    }

    // 열기만 하고 듣지는 않는 소켓은 연결이 거절돼서 연결 확인만으로는 쓰이고 있는 줄 모른다.
    @Test
    void 듣고_있지는_않지만_이미_열려_있는_포트도_건너뛴다() throws IOException {
        // given
        int free = FreePort.pick();
        try (Socket bound = new Socket()) {
            bound.bind(new InetSocketAddress(LOOPBACK, 0));
            IntSupplier candidates = sequence(bound.getLocalPort(), free);

            // when
            int picked = FreePort.pick(candidates);

            // then
            assertThat(picked).isEqualTo(free);
        }
    }

    // 맥(BSD)은 모든 주소를 듣는 소켓이 있어도 loopback 주소로는 열 수 있어서 연결 확인이 필요하다.
    @Test
    void 모든_주소를_듣고_있는_포트도_건너뛴다() throws IOException {
        // given
        int free = FreePort.pick();
        try (ServerSocket wildcard = new ServerSocket(0)) {
            IntSupplier candidates = sequence(wildcard.getLocalPort(), free);

            // when
            int picked = FreePort.pick(candidates);

            // then
            assertThat(picked).isEqualTo(free);
        }
    }

    @Test
    void 후보가_계속_사용_중이면_무한히_돌지_않고_예외를_던진다() throws IOException {
        try (ServerSocket busy = new ServerSocket(0, 1, LOOPBACK)) {
            // given
            IntSupplier alwaysBusy = busy::getLocalPort;

            // when, then
            assertThatThrownBy(() -> FreePort.pick(alwaysBusy))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    private static IntSupplier sequence(int... values) {
        AtomicInteger next = new AtomicInteger();
        return () -> values[next.getAndIncrement()];
    }

    private static InetAddress loopback() {
        try {
            return InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
