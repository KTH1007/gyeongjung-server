package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.SQLException;
import java.util.Properties;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;

// 값을 덮어쓰는 DbQueryTimeoutIT와 달리 설정 파일의 기본값이 그대로 JPA와 드라이버에 전달되는지 본다.
class DbTimeoutDefaultsIT extends AbstractMySqlIT {

    @Autowired DataSource dataSource;
    @Autowired Environment environment;

    @Test
    void JPA_쿼리_타임아웃의_기본값은_30초다() {
        // then
        assertThat(
                        environment.getProperty(
                                "spring.jpa.properties.jakarta.persistence.query.timeout"))
                .isEqualTo("30000");
    }

    @Test
    void JDBC_연결과_소켓_타임아웃은_드라이버_속성으로_전달된다() throws SQLException {
        // when
        Properties driver = dataSource.unwrap(HikariDataSource.class).getDataSourceProperties();

        // then
        assertThat(driver.getProperty("connectTimeout")).isEqualTo("3000");
        assertThat(driver.getProperty("socketTimeout")).isEqualTo("60000");
    }
}
