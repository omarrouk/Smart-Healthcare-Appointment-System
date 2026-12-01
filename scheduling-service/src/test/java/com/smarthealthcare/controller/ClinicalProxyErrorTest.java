package com.smarthealthcare.controller;

import com.smarthealthcare.dto.ApiError;
import com.smarthealthcare.integration.ClinicalServiceClient;
import com.smarthealthcare.integration.ClinicalServiceException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "app.bootstrap.admin.enabled=false")
@AutoConfigureMockMvc
class ClinicalProxyErrorTest {
    @Autowired private MockMvc mvc;
    @MockitoBean private ClinicalServiceClient clinical;

    @Test
    void downstreamErrorsUseThePublicRequestPath() throws Exception {
        when(clinical.prescription("abc")).thenThrow(new ClinicalServiceException(
                ApiError.of(HttpStatus.CONFLICT, "Document changed", "/internal/clinical/prescriptions/abc")));
        mvc.perform(get("/api/prescriptions/abc").with(user("patient").roles("PATIENT")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.path").value("/api/prescriptions/abc"))
                .andExpect(jsonPath("$.message").value("Document changed"));
    }
}
