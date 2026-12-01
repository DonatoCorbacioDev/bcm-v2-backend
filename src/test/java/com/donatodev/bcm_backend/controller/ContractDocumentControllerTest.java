package com.donatodev.bcm_backend.controller;

import static com.donatodev.bcm_backend.support.TestIds.uid;
import java.util.UUID;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Month;
import java.util.List;

import static org.hamcrest.Matchers.hasSize;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.donatodev.bcm_backend.dto.ContractDocumentDTO;
import com.donatodev.bcm_backend.dto.ContractTermsDTO;
import com.donatodev.bcm_backend.dto.DocumentAnalysisDTO;
import com.donatodev.bcm_backend.entity.BusinessAreas;
import com.donatodev.bcm_backend.entity.ContractStatus;
import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.entity.Counterparty;
import com.donatodev.bcm_backend.entity.CounterpartyType;
import com.donatodev.bcm_backend.entity.Roles;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.exception.ContractNotFoundException;
import com.donatodev.bcm_backend.repository.BusinessAreasRepository;
import com.donatodev.bcm_backend.repository.ContractDocumentRepository;
import com.donatodev.bcm_backend.repository.ContractsRepository;
import com.donatodev.bcm_backend.repository.CounterpartiesRepository;
import com.donatodev.bcm_backend.repository.RefreshTokenRepository;
import com.donatodev.bcm_backend.repository.RolesRepository;
import com.donatodev.bcm_backend.repository.UsersRepository;
import com.donatodev.bcm_backend.service.ContractDocumentService;
import com.donatodev.bcm_backend.service.FileDownload;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ContractDocumentControllerTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ContractsRepository contractsRepository;
    @Autowired private CounterpartiesRepository counterpartiesRepository;
    @Autowired private ContractDocumentRepository documentRepository;
    @Autowired private BusinessAreasRepository businessAreasRepository;
    @Autowired private RolesRepository rolesRepository;
    @Autowired private UsersRepository usersRepository;
    @Autowired private RefreshTokenRepository refreshTokenRepository;

    @MockitoBean private ContractDocumentService contractDocumentService;

    private UUID contractId;

    private static final byte[] VALID_PDF = "%PDF-1.4 fake pdf content for testing".getBytes();

    private ContractDocumentDTO sampleDocDTO(UUID contractId) {
        return new ContractDocumentDTO(uid(1), contractId, "contract.pdf", 1024L,
                "application/pdf", Instant.parse("2027-01-15T12:00:00Z"),
                "http://localhost:8090/api/v1/contracts/" + contractId + "/documents/1/download",
                uid(1), 1, 1);
    }

    @BeforeEach
    void setup() {
        refreshTokenRepository.deleteAll();
        documentRepository.deleteAll();
        contractsRepository.deleteAll();
        counterpartiesRepository.deleteAll();
        businessAreasRepository.deleteAll();
        usersRepository.deleteAll();
        rolesRepository.deleteAll();

        Roles role = rolesRepository.save(Roles.builder().role("ADMIN").build());
        rolesRepository.save(Roles.builder().role("MANAGER").build());
        usersRepository.save(Users.builder().username("admin").passwordHash("pw")
                .verified(true).role(role).build());

        BusinessAreas area = businessAreasRepository.save(
                BusinessAreas.builder().name("IT").description("IT dept").build());

        Contracts contract = contractsRepository.save(Contracts.builder()
                .counterparty(counterpartiesRepository.save(Counterparty.builder().name("Acme").type(CounterpartyType.CUSTOMER).build())).contractNumber("CTR-001")
                .businessArea(area).startDate(LocalDate.of(2027, Month.JUNE, 15))
                .status(ContractStatus.ACTIVE).build());

        contractId = contract.getId();
    }

    @Nested
    @DisplayName("POST /contracts/{id}/documents — upload")
    @org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @SuppressWarnings("unused")
    class Upload {

        @Test
        @Order(1)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Admin uploads a valid PDF — returns 201")
        void shouldUploadPdfSuccessfully() throws Exception {
            when(contractDocumentService.uploadDocument(any(UUID.class), any()))
                    .thenReturn(sampleDocDTO(contractId));

            MockMultipartFile file = new MockMultipartFile(
                    "file", "contract.pdf", "application/pdf", VALID_PDF);

            mockMvc.perform(multipart("/contracts/" + contractId + "/documents").file(file))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.fileName").value("contract.pdf"))
                    .andExpect(jsonPath("$.downloadUrl").exists());
        }

        @Test
        @Order(2)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Upload to non-existent contract returns 404")
        void shouldReturn404ForMissingContract() throws Exception {
            when(contractDocumentService.uploadDocument(any(UUID.class), any()))
                    .thenThrow(new ContractNotFoundException("Contract ID 99999 not found"));

            MockMultipartFile file = new MockMultipartFile(
                    "file", "contract.pdf", "application/pdf", VALID_PDF);

            mockMvc.perform(multipart("/contracts/" + uid(99999) + "/documents").file(file))
                    .andExpect(status().isNotFound());
        }

        @Test
        @Order(3)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Invalid file (non-PDF magic bytes) returns 400")
        void shouldRejectNonPdfFile() throws Exception {
            when(contractDocumentService.uploadDocument(any(UUID.class), any()))
                    .thenThrow(new IllegalArgumentException("Only PDF files are accepted"));

            MockMultipartFile file = new MockMultipartFile(
                    "file", "image.png", "image/png", "not a pdf".getBytes());

            mockMvc.perform(multipart("/contracts/" + contractId + "/documents").file(file))
                    .andExpect(status().isBadRequest());
        }

        @Test
        @Order(4)
        @DisplayName("Unauthenticated upload returns 401")
        void shouldReturn401WhenNotAuthenticated() throws Exception {
            MockMultipartFile file = new MockMultipartFile(
                    "file", "contract.pdf", "application/pdf", VALID_PDF);

            mockMvc.perform(multipart("/contracts/" + contractId + "/documents").file(file))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    @DisplayName("GET /contracts/{id}/documents — list")
    @org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @SuppressWarnings("unused")
    class ListDocuments {

        @Test
        @Order(1)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns empty list when no documents exist")
        void shouldReturnEmptyList() throws Exception {
            when(contractDocumentService.getDocuments(any(UUID.class))).thenReturn(List.of());

            mockMvc.perform(get("/contracts/" + contractId + "/documents"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$", hasSize(0)));
        }

        @Test
        @Order(2)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns list of documents with download URLs")
        void shouldReturnDocumentsWithUrls() throws Exception {
            when(contractDocumentService.getDocuments(any(UUID.class)))
                    .thenReturn(List.of(sampleDocDTO(contractId)));

            mockMvc.perform(get("/contracts/" + contractId + "/documents"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$", hasSize(1)))
                    .andExpect(jsonPath("$[0].fileName").value("contract.pdf"))
                    .andExpect(jsonPath("$[0].downloadUrl").exists());
        }
    }

    @Nested
    @DisplayName("POST /contracts/{id}/documents/{docId}/versions — upload new version")
    @org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @SuppressWarnings("unused")
    class UploadVersion {

        @Test
        @Order(1)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Admin uploads a new version — returns 201 with versionNumber 2")
        void shouldUploadNewVersionSuccessfully() throws Exception {
            ContractDocumentDTO versionTwo = new ContractDocumentDTO(uid(2), contractId, "contract-v2.pdf", 1024L,
                    "application/pdf", Instant.parse("2027-02-01T12:00:00Z"),
                    "http://localhost:8090/api/v1/contracts/" + contractId + "/documents/2/download",
                    uid(1), 2, 2);
            when(contractDocumentService.uploadNewVersion(any(UUID.class), any(UUID.class), any()))
                    .thenReturn(versionTwo);

            MockMultipartFile file = new MockMultipartFile(
                    "file", "contract-v2.pdf", "application/pdf", VALID_PDF);

            mockMvc.perform(multipart("/contracts/" + contractId + "/documents/" + uid(1) + "/versions").file(file))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.versionNumber").value(2))
                    .andExpect(jsonPath("$.versionGroupId").value(uid(1).toString()));
        }

        @Test
        @Order(2)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns 404 when base document not found")
        void shouldReturn404WhenBaseDocumentNotFound() throws Exception {
            when(contractDocumentService.uploadNewVersion(any(UUID.class), any(UUID.class), any()))
                    .thenThrow(new ContractNotFoundException("Document ID 999 not found"));

            MockMultipartFile file = new MockMultipartFile(
                    "file", "contract-v2.pdf", "application/pdf", VALID_PDF);

            mockMvc.perform(multipart("/contracts/" + contractId + "/documents/" + uid(999) + "/versions").file(file))
                    .andExpect(status().isNotFound());
        }
    }

    @Nested
    @DisplayName("GET /contracts/{id}/documents/{docId}/versions — version history")
    @org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @SuppressWarnings("unused")
    class VersionHistory {

        @Test
        @Order(1)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns all versions in the group, newest first")
        void shouldReturnVersionHistory() throws Exception {
            ContractDocumentDTO v2 = new ContractDocumentDTO(uid(2), contractId, "contract-v2.pdf", 1024L,
                    "application/pdf", Instant.parse("2027-02-01T12:00:00Z"),
                    "http://localhost:8090/api/v1/contracts/" + contractId + "/documents/2/download",
                    uid(1), 2, 2);
            when(contractDocumentService.getVersions(any(UUID.class), any(UUID.class)))
                    .thenReturn(List.of(v2, sampleDocDTO(contractId)));

            mockMvc.perform(get("/contracts/" + contractId + "/documents/" + uid(1) + "/versions"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$", hasSize(2)))
                    .andExpect(jsonPath("$[0].versionNumber").value(2))
                    .andExpect(jsonPath("$[1].versionNumber").value(1));
        }
    }

    @Nested
    @DisplayName("GET /contracts/{id}/documents/{docId}/diff/{otherId} — redline diff")
    @org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @SuppressWarnings("unused")
    class Diff {

        @Test
        @Order(1)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns the diff rows between two versions")
        void shouldReturnDiff() throws Exception {
            com.donatodev.bcm_backend.dto.DocumentDiffDTO diff = new com.donatodev.bcm_backend.dto.DocumentDiffDTO(
                    uid(1), "contract.pdf", uid(2), "contract-v2.pdf",
                    List.of(new com.donatodev.bcm_backend.dto.DiffLineDTO("CHANGE", "Amount: 1000", "Amount: 2000")));

            when(contractDocumentService.diffDocuments(any(UUID.class), any(UUID.class), any(UUID.class))).thenReturn(diff);

            mockMvc.perform(get("/contracts/" + contractId + "/documents/" + uid(1) + "/diff/" + uid(2)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.lines", hasSize(1)))
                    .andExpect(jsonPath("$.lines[0].tag").value("CHANGE"));
        }

        @Test
        @Order(2)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns 404 when a compared document is missing")
        void shouldReturn404WhenDocumentNotFound() throws Exception {
            when(contractDocumentService.diffDocuments(any(UUID.class), any(UUID.class), any(UUID.class)))
                    .thenThrow(new ContractNotFoundException("Document ID 999 not found"));

            mockMvc.perform(get("/contracts/" + contractId + "/documents/" + uid(1) + "/diff/" + uid(999)))
                    .andExpect(status().isNotFound());
        }
    }

    @Nested
    @DisplayName("GET /contracts/{id}/documents/{docId}/download — download")
    @org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @SuppressWarnings("unused")
    class Download {

        @Test
        @Order(1)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns PDF bytes with correct headers")
        void shouldDownloadDocumentSuccessfully() throws Exception {
            FileDownload download = new FileDownload(
                    VALID_PDF, "contract.pdf", "application/pdf");
            when(contractDocumentService.downloadDocument(any(UUID.class), any(UUID.class))).thenReturn(download);

            mockMvc.perform(get("/contracts/" + contractId + "/documents/" + uid(1) + "/download"))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType("application/pdf"))
                    .andExpect(content().bytes(VALID_PDF));
        }

        @Test
        @Order(2)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns 404 when document not found")
        void shouldReturn404WhenDocumentNotFound() throws Exception {
            when(contractDocumentService.downloadDocument(any(UUID.class), any(UUID.class)))
                    .thenThrow(new ContractNotFoundException("Document ID 999 not found"));

            mockMvc.perform(get("/contracts/" + contractId + "/documents/" + uid(999) + "/download"))
                    .andExpect(status().isNotFound());
        }

        @Test
        @Order(3)
        @DisplayName("Unauthenticated download returns 401")
        void shouldReturn401WhenNotAuthenticated() throws Exception {
            mockMvc.perform(get("/contracts/" + contractId + "/documents/" + uid(1) + "/download"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    @DisplayName("POST /contracts/{id}/documents/{docId}/extract — PDF analysis")
    @org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @SuppressWarnings("unused")
    class Extract {

        @Test
        @Order(1)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns extracted fields from PDF")
        void shouldExtractTextSuccessfully() throws Exception {
            DocumentAnalysisDTO result = new DocumentAnalysisDTO(
                    uid(1), "Customer: Test Corp\nTotal: EUR5000",
                    "Test Corp", null, null, null, "EUR5000");

            when(contractDocumentService.extractText(any(UUID.class), any(UUID.class))).thenReturn(result);

            mockMvc.perform(post("/contracts/" + contractId + "/documents/" + uid(1) + "/extract"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.detectedCustomerName").value("Test Corp"))
                    .andExpect(jsonPath("$.detectedAmount").value("EUR5000"));
        }

        @Test
        @Order(2)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns 404 when document not found")
        void shouldReturn404WhenDocumentNotFound() throws Exception {
            when(contractDocumentService.extractText(any(UUID.class), any(UUID.class)))
                    .thenThrow(new ContractNotFoundException("Document ID 999 not found"));

            mockMvc.perform(post("/contracts/" + contractId + "/documents/" + uid(999) + "/extract"))
                    .andExpect(status().isNotFound());
        }
    }

    @Nested
    @DisplayName("GET /contracts/{id}/documents/{docId}/terms — renewal and dates read by rules")
    @SuppressWarnings("unused")
    class Terms {

        @Test
        @WithMockUser(roles = "MANAGER")
        @DisplayName("Returns the terms with their source sentence, to a manager too")
        void shouldReturnTerms() throws Exception {
            when(contractDocumentService.readTerms(any(UUID.class), any(UUID.class))).thenReturn(new ContractTermsDTO(uid(1), java.util.List.of(
                    new ContractTermsDTO.Term(ContractTermsDTO.Field.NOTICE_DAYS, "90", "3 mesi",
                            "Salvo disdetta con preavviso di tre mesi."))));

            mockMvc.perform(get("/contracts/" + contractId + "/documents/" + uid(1) + "/terms"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.terms[0].field").value("NOTICE_DAYS"))
                    .andExpect(jsonPath("$.terms[0].value").value("90"))
                    .andExpect(jsonPath("$.terms[0].sentence").value("Salvo disdetta con preavviso di tre mesi."));
        }

        @Test
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns 404 when document not found")
        void shouldReturn404WhenDocumentNotFound() throws Exception {
            when(contractDocumentService.readTerms(any(UUID.class), any(UUID.class)))
                    .thenThrow(new ContractNotFoundException("Document ID 999 not found"));

            mockMvc.perform(get("/contracts/" + contractId + "/documents/" + uid(999) + "/terms"))
                    .andExpect(status().isNotFound());
        }

        @Test
        @WithMockUser(roles = "MANAGER")
        @DisplayName("POST .../terms/analysis queues the AI reading and answers with the terms and its status")
        void shouldQueueTheAiReading() throws Exception {
            when(contractDocumentService.requestTermsAnalysis(any(UUID.class), any(UUID.class))).thenReturn(
                    new ContractTermsDTO(uid(1), java.util.List.of(),
                            java.util.List.of("Il contratto si rinnova tacitamente salvo disdetta di 60 giorni."),
                            ContractTermsDTO.AiStatus.PENDING));

            mockMvc.perform(post("/contracts/" + contractId + "/documents/" + uid(1) + "/terms/analysis"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.aiStatus").value("PENDING"))
                    .andExpect(jsonPath("$.terms").isEmpty())
                    .andExpect(jsonPath("$.clauses[0]").value("Il contratto si rinnova tacitamente salvo disdetta di 60 giorni."));
        }

        @Test
        @WithMockUser(roles = "USER")
        @DisplayName("POST .../terms/analysis is refused to a plain user")
        void shouldRefuseAiReadingToUser() throws Exception {
            mockMvc.perform(post("/contracts/" + contractId + "/documents/" + uid(1) + "/terms/analysis"))
                    .andExpect(status().isForbidden());
        }
    }

    @Nested
    @DisplayName("POST /contracts/{id}/documents/{docId}/analyze-clause-risk")
    @org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @SuppressWarnings("unused")
    class AnalyzeClauseRisk {

        @Test
        @Order(1)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns the ML clause risk analysis JSON")
        void shouldAnalyzeClauseRiskSuccessfully() throws Exception {
            org.springframework.http.ResponseEntity<String> mlResponse =
                    org.springframework.http.ResponseEntity.ok("{\"clauses\":[]}");
            when(contractDocumentService.analyzeClauseRisk(any(UUID.class), any(UUID.class))).thenReturn(mlResponse);

            mockMvc.perform(post("/contracts/" + contractId + "/documents/" + uid(1) + "/analyze-clause-risk"))
                    .andExpect(status().isOk())
                    .andExpect(content().json("{\"clauses\":[]}"));
        }

        @Test
        @Order(2)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns 404 when document not found")
        void shouldReturn404WhenDocumentNotFound() throws Exception {
            when(contractDocumentService.analyzeClauseRisk(any(UUID.class), any(UUID.class)))
                    .thenThrow(new ContractNotFoundException("Document ID 999 not found"));

            mockMvc.perform(post("/contracts/" + contractId + "/documents/" + uid(999) + "/analyze-clause-risk"))
                    .andExpect(status().isNotFound());
        }

        @Test
        @Order(3)
        @DisplayName("Unauthenticated request returns 401")
        void shouldReturn401WhenNotAuthenticated() throws Exception {
            mockMvc.perform(post("/contracts/" + contractId + "/documents/" + uid(1) + "/analyze-clause-risk"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    @DisplayName("DELETE /contracts/{id}/documents/{docId}")
    @org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @SuppressWarnings("unused")
    class DeleteDocument {

        @Test
        @Order(1)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Admin deletes a document — returns 204")
        void shouldDeleteSuccessfully() throws Exception {
            doNothing().when(contractDocumentService).deleteDocument(any(UUID.class), any(UUID.class));

            mockMvc.perform(delete("/contracts/" + contractId + "/documents/" + uid(1)))
                    .andExpect(status().isNoContent());
        }

        @Test
        @Order(2)
        @WithMockUser(roles = "MANAGER")
        @DisplayName("Manager cannot delete — returns 403")
        void shouldReturn403ForManager() throws Exception {
            mockMvc.perform(delete("/contracts/" + contractId + "/documents/" + uid(1)))
                    .andExpect(status().isForbidden());
        }

        @Test
        @Order(3)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Delete non-existent document returns 404")
        void shouldReturn404WhenDocumentNotFound() throws Exception {
            doThrow(new ContractNotFoundException("Document ID 999 not found"))
                    .when(contractDocumentService).deleteDocument(any(UUID.class), any(UUID.class));

            mockMvc.perform(delete("/contracts/" + contractId + "/documents/" + uid(999)))
                    .andExpect(status().isNotFound());
        }
    }
}
