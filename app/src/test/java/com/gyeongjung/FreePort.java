package com.gyeongjung;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntSupplier;

// 시험이 "비어 있는" 포트가 필요할 때 쓴다. 운영체제에 포트 0을 주고 번호만 받아 소켓을 닫으면, 그 번호는 임시 포트 범위
// (리눅스 32768번부터, 맥 49152번부터)에 있어서 쓰기 전에 같은 빌드의 다른 시험, 컨테이너의 포트 매핑, 나가는 연결이
// 같은 번호를 잡을 수 있다(E-015). 그래서 그 범위 밖에서 무작위로 고르고, 지금 듣고 있는 곳이 없는지 확인한다.
final class FreePort {

    private static final int FIRST = 20_000;
    private static final int LAST = 29_999;
    private static final int MAX_ATTEMPTS = 200;
    private static final int PROBE_TIMEOUT_MILLIS = 200;
    private static final InetAddress LOOPBACK = loopback();

    private FreePort() {}

    static int pick() {
        return pick(() -> ThreadLocalRandom.current().nextInt(FIRST, LAST + 1));
    }

    static int pick(IntSupplier candidates) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            int port = candidates.getAsInt();
            if (canBind(port) && nobodyAnswers(port)) {
                return port;
            }
        }
        throw new IllegalStateException("비어 있는 포트를 " + MAX_ATTEMPTS + "번 시도해도 찾지 못했다");
    }

    private static boolean canBind(int port) {
        try (ServerSocket socket = new ServerSocket(port, 1, LOOPBACK)) {
            return socket.isBound();
        } catch (IOException inUse) {
            return false;
        }
    }

    // 맥(BSD)은 모든 주소를 듣는 소켓이 있어도 loopback 주소로는 열 수 있어서, 연결이 거절되는지도 같이 본다.
    private static boolean nobodyAnswers(int port) {
        try (Socket probe = new Socket()) {
            probe.connect(new InetSocketAddress(LOOPBACK, port), PROBE_TIMEOUT_MILLIS);
            return false;
        } catch (ConnectException refused) {
            return true;
        } catch (IOException unclear) {
            return false;
        }
    }

    private static InetAddress loopback() {
        try {
            return InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
