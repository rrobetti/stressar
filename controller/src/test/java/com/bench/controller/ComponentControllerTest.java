package com.bench.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "stressar.admin.password=test-password-123",
        "spring.datasource.url=jdbc:h2:mem:catalogue;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class ComponentControllerTest {
    @Autowired MockMvc mvc;

    @Test
    void catalogueRequiresAuthenticationAndListsComponentTypes() throws Exception {
        mvc.perform(get("/api/components")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/components").with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem("postgresql")))
                .andExpect(jsonPath("$[*].id", hasItem("open-j-proxy")))
                .andExpect(jsonPath("$[*].id", hasItem("prometheus")));
    }
}
