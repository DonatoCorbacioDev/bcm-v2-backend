package com.donatodev.bcm_backend.controller;

import static com.donatodev.bcm_backend.support.TestIds.uid;
import java.util.UUID;
import java.math.BigDecimal;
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
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.donatodev.bcm_backend.dto.ElectronicInvoiceDTO;
import com.donatodev.bcm_backend.dto.InvoiceLineItemDTO;
import com.donatodev.bcm_backend.dto.UpdateInvoicePaymentDetailsRequest;
import tools.jackson.databind.ObjectMapper;
import com.donatodev.bcm_backend.entity.BusinessAreas;
import com.donatodev.bcm_backend.entity.ContractStatus;
import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.entity.Counterparty;
import com.donatodev.bcm_backend.entity.CounterpartyType;
import com.donatodev.bcm_backend.entity.Roles;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.exception.ContractNotFoundException;
import com.donatodev.bcm_backend.repository.BusinessAreasRepository;
import com.donatodev.bcm_backend.repository.ContractsRepository;
import com.donatodev.bcm_backend.repository.CounterpartiesRepository;
import com.donatodev.bcm_backend.repository.ElectronicInvoiceRepository;
import com.donatodev.bcm_backend.repository.RefreshTokenRepository;
import com.donatodev.bcm_backend.repository.RolesRepository;
import com.donatodev.bcm_backend.repository.UsersRepository;
import com.donatodev.bcm_backend.service.ElectronicInvoiceService;
import com.donatodev.bcm_backend.service.FileDownload;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ElectronicInvoiceControllerTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ContractsRepository contractsRepository;
    @Autowired private CounterpartiesRepository counterpartiesRepository;
    @Autowired private ElectronicInvoiceRepository electronicInvoiceRepository;
    @Autowired private BusinessAreasRepository businessAreasRepository;
    @Autowired private RolesRepository rolesRepository;
    @Autowired private UsersRepository usersRepository;
    @Autowired private RefreshTokenRepository refreshTokenRepository;
    @Autowired private ObjectMapper objectMapper;

    @MockitoBean private ElectronicInvoiceService electronicInvoiceService;

    private UUID contractId;

    private static final byte[] VALID_XML = "<?xml version=\"1.0\"?><FatturaElettronica></FatturaElettronica>".getBytes();

    private List<InvoiceLineItemDTO> sampleLineItems() {
        return List.of(new InvoiceLineItemDTO(1, "Servizio di consulenza", new BigDecimal("10.00"),
                "HUR", new BigDecimal("100.00"), new BigDecimal("1000.00"), new BigDecimal("22.00")));
    }

    private ElectronicInvoiceDTO sampleInvoiceDTO(UUID contractId) {
        return new ElectronicInvoiceDTO(uid(1), contractId, "invoice.xml", (long) VALID_XML.length,
                Instant.parse("2027-01-15T12:00:00Z"),
                "http://localhost:8090/api/v1/contracts/" + contractId + "/invoices/1/download",
                "Acme Forniture S.r.l.", "IT12345678901", "TD01", "2024/001",
                LocalDate.of(2024, Month.MARCH, 15), new BigDecimal("1220.00"), "EUR", sampleLineItems(),
                null, null, null, null,
                com.donatodev.bcm_backend.entity.InvoiceMatchStatus.UNMATCHED, null, null, null, null);
    }

    @BeforeEach
    void setup() {
        refreshTokenRepository.deleteAll();
        electronicInvoiceRepository.deleteAll();
        contractsRepository.deleteAll();
        businessAreasRepository.deleteAll();
        usersRepository.deleteAll();
        rolesRepository.deleteAll();

        Roles role = rolesRepository.save(Roles.builder().role("ADMIN").build());
        rolesRepository.save(Roles.builder().role("MANAGER").build());
        usersRepository.save(Users.builder().username("admin").passwordHash("pw")
                .verified(true).role(role).build());

        BusinessAreas area = businessAreasRepository.save(
                BusinessAreas.builder().name("IT").description("IT dept").build());

        Counterparty counterparty = counterpartiesRepository.save(Counterparty.builder().name("Acme").type(CounterpartyType.CUSTOMER).build());
        Contracts contract = contractsRepository.save(Contracts.builder()
                .counterparty(counterparty).contractNumber("CTR-001")
                .businessArea(area).startDate(LocalDate.of(2027, Month.JUNE, 15))
                .status(ContractStatus.ACTIVE).build());

        contractId = contract.getId();
    }

    @Nested
    @DisplayName("POST /contracts/{id}/invoices — upload")
    @org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @SuppressWarnings("unused")
    class Upload {

        @Test
        @Order(1)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Admin uploads a valid FatturaPA XML — returns 201")
        void shouldUploadInvoiceSuccessfully() throws Exception {
            when(electronicInvoiceService.uploadInvoice(any(UUID.class), any()))
                    .thenReturn(sampleInvoiceDTO(contractId));

            MockMultipartFile file = new MockMultipartFile(
                    "file", "invoice.xml", "application/xml", VALID_XML);

            mockMvc.perform(multipart("/contracts/" + contractId + "/invoices").file(file))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.supplierName").value("Acme Forniture S.r.l."))
                    .andExpect(jsonPath("$.invoiceNumber").value("2024/001"))
                    .andExpect(jsonPath("$.lineItems", hasSize(1)));
        }

        @Test
        @Order(2)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Upload to non-existent contract returns 404")
        void shouldReturn404ForMissingContract() throws Exception {
            when(electronicInvoiceService.uploadInvoice(any(UUID.class), any()))
                    .thenThrow(new ContractNotFoundException("Contract ID 99999 not found"));

            MockMultipartFile file = new MockMultipartFile(
                    "file", "invoice.xml", "application/xml", VALID_XML);

            mockMvc.perform(multipart("/contracts/" + uid(99999) + "/invoices").file(file))
                    .andExpect(status().isNotFound());
        }

        @Test
        @Order(3)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Invalid XML returns 400")
        void shouldRejectInvalidXml() throws Exception {
            when(electronicInvoiceService.uploadInvoice(any(UUID.class), any()))
                    .thenThrow(new IllegalArgumentException("Invalid or malformed XML"));

            MockMultipartFile file = new MockMultipartFile(
                    "file", "invoice.xml", "application/xml", "not xml".getBytes());

            mockMvc.perform(multipart("/contracts/" + contractId + "/invoices").file(file))
                    .andExpect(status().isBadRequest());
        }

        @Test
        @Order(4)
        @DisplayName("Unauthenticated upload returns 401")
        void shouldReturn401WhenNotAuthenticated() throws Exception {
            MockMultipartFile file = new MockMultipartFile(
                    "file", "invoice.xml", "application/xml", VALID_XML);

            mockMvc.perform(multipart("/contracts/" + contractId + "/invoices").file(file))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    @DisplayName("GET /contracts/{id}/invoices — list")
    @org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @SuppressWarnings("unused")
    class ListInvoices {

        @Test
        @Order(1)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns empty list when no invoices exist")
        void shouldReturnEmptyList() throws Exception {
            when(electronicInvoiceService.getInvoices(any(UUID.class))).thenReturn(List.of());

            mockMvc.perform(get("/contracts/" + contractId + "/invoices"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$", hasSize(0)));
        }

        @Test
        @Order(2)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns list of invoices with line items")
        void shouldReturnInvoicesWithLineItems() throws Exception {
            when(electronicInvoiceService.getInvoices(any(UUID.class)))
                    .thenReturn(List.of(sampleInvoiceDTO(contractId)));

            mockMvc.perform(get("/contracts/" + contractId + "/invoices"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$", hasSize(1)))
                    .andExpect(jsonPath("$[0].invoiceNumber").value("2024/001"))
                    .andExpect(jsonPath("$[0].lineItems", hasSize(1)));
        }
    }

    @Nested
    @DisplayName("GET /contracts/{id}/invoices/{invoiceId} — detail")
    @org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @SuppressWarnings("unused")
    class GetInvoiceDetail {

        @Test
        @Order(1)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns invoice detail with line items")
        void shouldReturnInvoiceDetail() throws Exception {
            when(electronicInvoiceService.getInvoice(any(UUID.class), any(UUID.class)))
                    .thenReturn(sampleInvoiceDTO(contractId));

            mockMvc.perform(get("/contracts/" + contractId + "/invoices/" + uid(1)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.supplierVatNumber").value("IT12345678901"))
                    .andExpect(jsonPath("$.lineItems[0].description").value("Servizio di consulenza"));
        }

        @Test
        @Order(2)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns 404 when invoice not found")
        void shouldReturn404WhenInvoiceNotFound() throws Exception {
            when(electronicInvoiceService.getInvoice(any(UUID.class), any(UUID.class)))
                    .thenThrow(new ContractNotFoundException("Invoice ID 999 not found for contract " + contractId));

            mockMvc.perform(get("/contracts/" + contractId + "/invoices/" + uid(999)))
                    .andExpect(status().isNotFound());
        }
    }

    @Nested
    @DisplayName("GET /contracts/{id}/invoices/{invoiceId}/download — download")
    @org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @SuppressWarnings("unused")
    class Download {

        @Test
        @Order(1)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns XML bytes with correct headers")
        void shouldDownloadInvoiceSuccessfully() throws Exception {
            FileDownload download = new FileDownload(VALID_XML, "invoice.xml", "application/xml");
            when(electronicInvoiceService.downloadInvoice(any(UUID.class), any(UUID.class))).thenReturn(download);

            mockMvc.perform(get("/contracts/" + contractId + "/invoices/" + uid(1) + "/download"))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType("application/xml"))
                    .andExpect(content().bytes(VALID_XML));
        }

        @Test
        @Order(2)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Returns 404 when invoice not found")
        void shouldReturn404WhenInvoiceNotFound() throws Exception {
            when(electronicInvoiceService.downloadInvoice(any(UUID.class), any(UUID.class)))
                    .thenThrow(new ContractNotFoundException("Invoice ID 999 not found for contract " + contractId));

            mockMvc.perform(get("/contracts/" + contractId + "/invoices/" + uid(999) + "/download"))
                    .andExpect(status().isNotFound());
        }

        @Test
        @Order(3)
        @DisplayName("Unauthenticated download returns 401")
        void shouldReturn401WhenNotAuthenticated() throws Exception {
            mockMvc.perform(get("/contracts/" + contractId + "/invoices/" + uid(1) + "/download"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    @DisplayName("DELETE /contracts/{id}/invoices/{invoiceId}")
    @org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @SuppressWarnings("unused")
    class DeleteInvoice {

        @Test
        @Order(1)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Admin deletes an invoice — returns 204")
        void shouldDeleteSuccessfully() throws Exception {
            doNothing().when(electronicInvoiceService).deleteInvoice(any(UUID.class), any(UUID.class));

            mockMvc.perform(delete("/contracts/" + contractId + "/invoices/" + uid(1)))
                    .andExpect(status().isNoContent());
        }

        @Test
        @Order(2)
        @WithMockUser(roles = "MANAGER")
        @DisplayName("Manager cannot delete — returns 403")
        void shouldReturn403ForManager() throws Exception {
            mockMvc.perform(delete("/contracts/" + contractId + "/invoices/" + uid(1)))
                    .andExpect(status().isForbidden());
        }

        @Test
        @Order(3)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Delete non-existent invoice returns 404")
        void shouldReturn404WhenInvoiceNotFound() throws Exception {
            doThrow(new ContractNotFoundException("Invoice ID 999 not found for contract " + contractId))
                    .when(electronicInvoiceService).deleteInvoice(any(UUID.class), any(UUID.class));

            mockMvc.perform(delete("/contracts/" + contractId + "/invoices/" + uid(999)))
                    .andExpect(status().isNotFound());
        }
    }

    @Nested
    @DisplayName("PATCH /contracts/{id}/invoices/{invoiceId}/payment-details")
    @org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @SuppressWarnings("unused")
    class UpdatePaymentDetails {

        @Test
        @Order(1)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Admin sets supplier IBAN/BIC/due date — returns 200")
        void shouldUpdatePaymentDetailsSuccessfully() throws Exception {
            var request = new UpdateInvoicePaymentDetailsRequest("DE89370400440532013000", "COBADEFFXXX",
                    LocalDate.of(2024, Month.JUNE, 30));
            when(electronicInvoiceService.updatePaymentDetails(any(UUID.class), any(UUID.class), any()))
                    .thenReturn(sampleInvoiceDTO(contractId));

            mockMvc.perform(patch("/contracts/" + contractId + "/invoices/" + uid(1) + "/payment-details")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(request)))
                    .andExpect(status().isOk());
        }

        @Test
        @Order(2)
        @WithMockUser(roles = "MANAGER")
        @DisplayName("Manager can also set payment details — returns 200")
        void shouldAllowManager() throws Exception {
            var request = new UpdateInvoicePaymentDetailsRequest("DE89370400440532013000", null, null);
            when(electronicInvoiceService.updatePaymentDetails(any(UUID.class), any(UUID.class), any()))
                    .thenReturn(sampleInvoiceDTO(contractId));

            mockMvc.perform(patch("/contracts/" + contractId + "/invoices/" + uid(1) + "/payment-details")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(request)))
                    .andExpect(status().isOk());
        }

        @Test
        @Order(3)
        @DisplayName("Blank IBAN is accepted — null/blank now means \"leave unchanged\" or \"clear\", not an error")
        @WithMockUser(roles = "ADMIN")
        void shouldAcceptBlankIban() throws Exception {
            var request = new UpdateInvoicePaymentDetailsRequest("", null, null);
            when(electronicInvoiceService.updatePaymentDetails(any(UUID.class), any(UUID.class), any()))
                    .thenReturn(sampleInvoiceDTO(contractId));

            mockMvc.perform(patch("/contracts/" + contractId + "/invoices/" + uid(1) + "/payment-details")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(request)))
                    .andExpect(status().isOk());
        }

        @Test
        @Order(4)
        @DisplayName("Supplier IBAN longer than 34 characters fails validation — returns 400")
        @WithMockUser(roles = "ADMIN")
        void shouldReturn400ForOversizedIban() throws Exception {
            var request = new UpdateInvoicePaymentDetailsRequest("A".repeat(35), null, null);

            mockMvc.perform(patch("/contracts/" + contractId + "/invoices/" + uid(1) + "/payment-details")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(request)))
                    .andExpect(status().isBadRequest());
        }
    }

    @Nested
    @DisplayName("POST /contracts/{id}/invoices/{invoiceId}/match/confirm")
    @org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @SuppressWarnings("unused")
    class ConfirmMatch {

        @Test
        @Order(1)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Admin confirms the suggested match — returns 200")
        void shouldConfirmSuccessfully() throws Exception {
            when(electronicInvoiceService.confirmMatch(any(UUID.class), any(UUID.class), any()))
                    .thenReturn(sampleInvoiceDTO(contractId));

            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .post("/contracts/" + contractId + "/invoices/" + uid(1) + "/match/confirm")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isOk());
        }

        @Test
        @Order(2)
        @WithMockUser(roles = "MANAGER")
        @DisplayName("A responsabile gets past the role check: the service then allows only their own contracts")
        void shouldLetAManagerReachTheService() throws Exception {
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .post("/contracts/" + contractId + "/invoices/" + uid(1) + "/match/confirm"))
                    .andExpect(status().isOk());
            verify(electronicInvoiceService).confirmMatch(any(UUID.class), any(UUID.class), any());
        }

        @Test
        @Order(3)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Confirming with no candidate returns 400")
        void shouldReturn400WhenNoCandidate() throws Exception {
            when(electronicInvoiceService.confirmMatch(any(UUID.class), any(UUID.class), any()))
                    .thenThrow(new IllegalArgumentException("Nessun abbinamento da confermare per la fattura 1"));

            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .post("/contracts/" + contractId + "/invoices/" + uid(1) + "/match/confirm"))
                    .andExpect(status().isBadRequest());
        }
    }

    @Nested
    @DisplayName("POST /contracts/{id}/invoices/{invoiceId}/match/reject")
    @org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @SuppressWarnings("unused")
    class RejectMatch {

        @Test
        @Order(1)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Admin rejects the suggested match — returns 200")
        void shouldRejectSuccessfully() throws Exception {
            when(electronicInvoiceService.rejectMatch(any(UUID.class), any(UUID.class)))
                    .thenReturn(sampleInvoiceDTO(contractId));

            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .post("/contracts/" + contractId + "/invoices/" + uid(1) + "/match/reject"))
                    .andExpect(status().isOk());
        }

        @Test
        @Order(2)
        @WithMockUser(roles = "MANAGER")
        @DisplayName("A responsabile gets past the role check: the service then allows only their own contracts")
        void shouldLetAManagerReachTheService() throws Exception {
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .post("/contracts/" + contractId + "/invoices/" + uid(1) + "/match/reject"))
                    .andExpect(status().isOk());
            verify(electronicInvoiceService).rejectMatch(any(UUID.class), any(UUID.class));
        }
    }

    @Nested
    @DisplayName("POST /contracts/{id}/invoices/match/recompute")
    @org.junit.jupiter.api.TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @SuppressWarnings("unused")
    class RecomputeMatches {

        @Test
        @Order(1)
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Admin recomputes matches for the contract — returns 200 with the updated list")
        void shouldRecomputeSuccessfully() throws Exception {
            when(electronicInvoiceService.recomputeMatches(any(UUID.class)))
                    .thenReturn(List.of(sampleInvoiceDTO(contractId)));

            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .post("/contracts/" + contractId + "/invoices/match/recompute"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$", hasSize(1)));
        }

        @Test
        @Order(2)
        @WithMockUser(roles = "MANAGER")
        @DisplayName("Manager cannot recompute — returns 403")
        void shouldReturn403ForManager() throws Exception {
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .post("/contracts/" + contractId + "/invoices/match/recompute"))
                    .andExpect(status().isForbidden());
        }
    }
}
