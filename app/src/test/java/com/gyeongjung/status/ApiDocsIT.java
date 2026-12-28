package com.gyeongjung.status;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gyeongjung.shared.MySqlContainerSupport;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

// 시험의 의존성은 운영 jar와 같이 developmentOnly를 뺀 것이라, springdoc이 운영에 들어가면 여기서 200이 나온다.
@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class ApiDocsIT extends MySqlContainerSupport {

    @Autowired WebApplicationContext context;

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/v3/api-docs",
                "/swagger-ui.html",
                "/swagger-ui/index.html",
                "/webjars/swagger-ui/index.html"
            })
    void 운영_구성에서는_API_문서_주소가_404다(String path) throws Exception {
        MockMvcBuilders.webAppContextSetup(context)
                .build()
                .perform(get(path))
                .andExpect(status().isNotFound());
    }
}
