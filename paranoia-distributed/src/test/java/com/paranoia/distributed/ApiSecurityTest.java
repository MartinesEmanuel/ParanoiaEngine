package com.paranoia.distributed;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(JobController.class)
@Import(ApiSecurityConfiguration.class)
@ActiveProfiles("api")
@TestPropertySource(properties = {
    "paranoia.security.api-token=test-operator-token-123456",
    "paranoia.source-root=/tmp/paranoia-security-test"
})
class ApiSecurityTest {
    private static final UUID JOB_ID = UUID.fromString("e7f3bdf1-c08d-45c8-bbbc-a3e49beec635");
    private static final String URL = "/api/v1/analyses/" + JOB_ID;

    @Autowired MockMvc mvc;
    @MockBean JobStore store;

    @Test
    void missingOrInvalidCredentialsCannotReadOrCancelAJob() throws Exception {
        mvc.perform(get(URL)).andExpect(status().isUnauthorized())
            .andExpect(header().string("WWW-Authenticate", "Bearer"));
        mvc.perform(get(URL).header("Authorization", "Bearer wrong-token"))
            .andExpect(status().isUnauthorized());
        mvc.perform(get(URL).header("Authorization", "Bearer test-operator-token-123456-extra"))
            .andExpect(status().isUnauthorized());
        mvc.perform(get(URL).header("Authorization", "Basic test-operator-token-123456"))
            .andExpect(status().isUnauthorized());
        mvc.perform(post(URL + "/cancel")).andExpect(status().isUnauthorized());
    }

    @Test
    void validCredentialCanReadAndSubmit() throws Exception {
        when(store.get(JOB_ID)).thenReturn(Map.of("id", JOB_ID, "status", "COMPLETED"));
        when(store.create("fixtures")).thenReturn(JOB_ID);
        mvc.perform(get(URL).header("Authorization", "Bearer test-operator-token-123456"))
            .andExpect(status().isOk());
        mvc.perform(post("/api/v1/analyses")
            .header("Authorization", "Bearer test-operator-token-123456")
            .contentType(MediaType.APPLICATION_JSON).content("{\"path\":\"fixtures\"}"))
            .andExpect(status().isAccepted());
        when(store.cancel(JOB_ID)).thenReturn(true);
        mvc.perform(post(URL + "/cancel")
            .header("Authorization", "Bearer test-operator-token-123456"))
            .andExpect(status().isNoContent());
    }
}
