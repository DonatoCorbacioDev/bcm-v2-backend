package com.donatodev.bcm_backend.security;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.donatodev.bcm_backend.service.ContractDocumentService;
import com.donatodev.bcm_backend.service.MlProxyService;
import com.donatodev.bcm_backend.service.SemanticSearchService;

/**
 * With the hidden AI switched off, as in production, its endpoints answer 404
 * and never reach the model: the API offers what /trasparenza-ai says.
 */
@SpringBootTest(properties = "bcm.ai.experimental.enabled=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ExperimentalAiGateTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private MlProxyService mlProxyService;

    @MockitoBean
    private SemanticSearchService semanticSearchService;

    @MockitoBean
    private ContractDocumentService documentService;

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("forecast, risk scores, anomalies and the agent's insights answer 404")
    void mlReadsAreSwitchedOff() throws Exception {
        for (String path : new String[] {"/forecast", "/risk-scores", "/anomalies", "/agent/insights"}) {
            mockMvc.perform(get(path))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.message").value("Funzione non disponibile"));
        }
        verifyNoInteractions(mlProxyService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("a question to the agent answers 404")
    void agentQuestionIsSwitchedOff() throws Exception {
        mockMvc.perform(post("/agent/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Any question\"}"))
                .andExpect(status().isNotFound());
        verifyNoInteractions(mlProxyService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("semantic search answers 404")
    void semanticSearchIsSwitchedOff() throws Exception {
        mockMvc.perform(post("/contracts/search/semantic")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"rinnovo\"}"))
                .andExpect(status().isNotFound());
        verifyNoInteractions(semanticSearchService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("clause risk on a document answers 404")
    void clauseRiskIsSwitchedOff() throws Exception {
        mockMvc.perform(post("/contracts/{c}/documents/{d}/analyze-clause-risk", UUID.randomUUID(), UUID.randomUUID()))
                .andExpect(status().isNotFound());
        verifyNoInteractions(documentService);
    }

    @Test
    @DisplayName("without a login the answer is still 401, not a hint the endpoint exists or not")
    void loginStillComesFirst() throws Exception {
        mockMvc.perform(get("/forecast")).andExpect(status().isUnauthorized());
    }
}
