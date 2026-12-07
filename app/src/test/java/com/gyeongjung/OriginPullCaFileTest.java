package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import org.junit.jupiter.api.Test;

// nginx가 클라이언트 인증서의 서명자로 믿는 CA 파일(ops/nginx/origin-pull-ca.pem)의 약속을 지킨다(#39).
// 이 파일은 저장소에 올라가므로 공개 인증서여야 하고, 개인 키가 섞여 들어가면 안 된다. 만료일 기준의 시험은 일부러 두지 않는다
// (시간이 지나면 코드를 안 바꿨는데 CI가 깨진다). 만료 확인은 docs/runbook.md의 정기 점검이 맡는다.
class OriginPullCaFileTest {

    private static final Path CA = RepositoryFiles.root().resolve("ops/nginx/origin-pull-ca.pem");

    @Test
    void 파일은_인증서_하나만_담고_개인_키는_없다() throws IOException {
        // when
        String pem = Files.readString(CA);

        // then
        assertThat(pem).containsOnlyOnce("BEGIN CERTIFICATE");
        // 저장소에 올라가는 파일이라 개인 키(어떤 종류든)가 섞여 있으면 안 된다.
        assertThat(pem).doesNotContain("PRIVATE KEY");
    }

    @Test
    void 자체_서명한_CA_인증서이고_인증서_서명에_쓸_수_있다() throws IOException, CertificateException {
        // when
        X509Certificate ca = certificate();

        // then
        assertThat(ca.getBasicConstraints()).as("CA:TRUE").isGreaterThanOrEqualTo(0);
        // keyCertSign은 KeyUsage의 6번째(인덱스 5) 비트다.
        assertThat(ca.getKeyUsage()[5]).as("keyCertSign").isTrue();
        assertThat(ca.getSubjectX500Principal())
                .as("자체 서명(주체와 발급자가 같다)")
                .isEqualTo(ca.getIssuerX500Principal());
        // 자기 공개 키로 서명이 검증되어야 한다. 다른 CA가 서명한 중간 인증서나 서명이 깨진 파일을 거른다.
        try {
            ca.verify(ca.getPublicKey());
        } catch (Exception e) {
            throw new AssertionError("자기 서명이 검증되지 않는다", e);
        }
    }

    @Test
    void CA의_유효_기간은_클라이언트_인증서_기본_2년보다_훨씬_길다() throws IOException, CertificateException {
        // when
        X509Certificate ca = certificate();
        Duration validity =
                Duration.between(ca.getNotBefore().toInstant(), ca.getNotAfter().toInstant());

        // then
        // CA가 먼저 만료되면 그 아래 클라이언트 인증서가 아직 유효해도 쓸 수 없다. ops/tls/make-origin-pull-cert.sh의
        // 기본(3650일)이다.
        assertThat(validity.toDays()).isGreaterThanOrEqualTo(3650);
    }

    private static X509Certificate certificate() throws IOException, CertificateException {
        byte[] pem = Files.readString(CA).getBytes(StandardCharsets.UTF_8);
        return (X509Certificate)
                CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(pem));
    }
}
