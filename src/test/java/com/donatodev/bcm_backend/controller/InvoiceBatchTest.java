/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.Month;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.donatodev.bcm_backend.entity.BusinessAreas;
import com.donatodev.bcm_backend.entity.ContractStatus;
import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.entity.Counterparty;
import com.donatodev.bcm_backend.entity.CounterpartyType;
import com.donatodev.bcm_backend.entity.Managers;
import com.donatodev.bcm_backend.entity.Organization;
import com.donatodev.bcm_backend.entity.Roles;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.jwt.JwtUtils;
import com.donatodev.bcm_backend.repository.BusinessAreasRepository;
import com.donatodev.bcm_backend.repository.ContractsRepository;
import com.donatodev.bcm_backend.repository.CounterpartiesRepository;
import com.donatodev.bcm_backend.repository.ElectronicInvoiceRepository;
import com.donatodev.bcm_backend.repository.ManagersRepository;
import com.donatodev.bcm_backend.repository.OrganizationRepository;
import com.donatodev.bcm_backend.repository.RolesRepository;
import com.donatodev.bcm_backend.repository.UsersRepository;
import com.donatodev.bcm_backend.util.TestDataCleaner;

/**
 * The month's invoices at once, end to end: the ZIP goes in over HTTP, each
 * invoice lands in its supplier's contract, and nothing crosses a manager's or
 * an organization's boundary.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("POST /invoices/batch")
class InvoiceBatchTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private OrganizationRepository organizationRepository;
    @Autowired private UsersRepository usersRepository;
    @Autowired private RolesRepository rolesRepository;
    @Autowired private BusinessAreasRepository businessAreasRepository;
    @Autowired private ManagersRepository managersRepository;
    @Autowired private ContractsRepository contractsRepository;
    @Autowired private CounterpartiesRepository counterpartiesRepository;
    @Autowired private ElectronicInvoiceRepository invoiceRepository;
    @Autowired private JwtUtils jwtUtils;
    @Autowired private TestDataCleaner testDataCleaner;

    private Contracts acmeContract;
    private String adminToken;
    private String ownerManagerToken;
    private String colleagueManagerToken;
    private String otherOrgAdminToken;

    @BeforeEach
    void setUp() {
        cleanUp();

        Organization org = organizationRepository.save(Organization.builder().name("Prova Fatture").slug("prova-fatture").build());
        Organization other = organizationRepository.save(Organization.builder().name("Altra").slug("altra").build());
        Roles admin = rolesRepository.save(Roles.builder().role("ADMIN").build());
        Roles manager = rolesRepository.save(Roles.builder().role("MANAGER").build());
        BusinessAreas area = businessAreasRepository.save(
                BusinessAreas.builder().name("Acquisti").description("Acquisti").organization(org).build());
        Managers giorgio = managersRepository.save(Managers.builder().firstName("Giorgio").lastName("Bianchi")
                .email("giorgio@prova.example").organization(org).build());
        Managers anna = managersRepository.save(Managers.builder().firstName("Anna").lastName("Verdi")
                .email("anna@prova.example").organization(org).build());

        // The sample invoice's supplier: Acme Forniture S.r.l., P.IVA IT12345678901, dated 15/03/2024.
        Counterparty acme = counterpartiesRepository.save(Counterparty.builder().name("Acme Forniture S.r.l.")
                .type(CounterpartyType.SUPPLIER).vatNumber("12345678901").organization(org).build());
        acmeContract = contractsRepository.save(Contracts.builder().counterparty(acme).contractNumber("ACME-2024")
                .wbsCode("W").projectName("Forniture").businessArea(area).manager(giorgio)
                .status(ContractStatus.ACTIVE).startDate(LocalDate.of(2024, Month.JANUARY, 1))
                .endDate(LocalDate.of(2024, Month.DECEMBER, 31)).organization(org).build());

        adminToken = token("admin-prova", admin, org, null);
        ownerManagerToken = token("giorgio@prova.example", manager, org, giorgio);
        colleagueManagerToken = token("anna@prova.example", manager, org, anna);
        otherOrgAdminToken = token("admin-altra", admin, other, null);
    }

    /** Invoices first: they point at contracts. Also after each test, so no row is left for the next class. */
    @org.junit.jupiter.api.AfterEach
    void cleanUp() {
        invoiceRepository.deleteAll();
        testDataCleaner.clean();
        counterpartiesRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    private String token(String username, Roles role, Organization org, Managers manager) {
        Users user = usersRepository.save(Users.builder().username(username).passwordHash("irrelevant").verified(true)
                .role(role).organization(org).manager(manager).build());
        return jwtUtils.generateTokenFromUser(user);
    }

    private static byte[] cassettoZip() throws Exception {
        byte[] sample = Files.readAllBytes(Path.of("src/test/resources/fattura-pa-sample.xml"));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("marzo/IT12345678901_00001.xml"));
            zip.write(sample);
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("marzo/IT12345678901_00001_MT_001.xml"));
            zip.write(sample);
            zip.closeEntry();
        }
        return out.toByteArray();
    }

    private org.springframework.test.web.servlet.ResultActions upload(String token) throws Exception {
        return mockMvc.perform(multipart("/invoices/batch")
                .file(new MockMultipartFile("files", "fatture-marzo.zip", "application/zip", cassettoZip()))
                .header("Authorization", "Bearer " + token));
    }

    @Test
    @DisplayName("puts the invoice in its supplier's contract, leaves out the SdI metadata, and skips it the second time")
    void assignsThenSkipsTheDuplicate() throws Exception {
        upload(adminToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].status").value("ASSIGNED"))
                .andExpect(jsonPath("$[0].contractNumber").value("ACME-2024"))
                .andExpect(jsonPath("$[0].supplierName").value("Acme Forniture S.r.l."));
        assertThat(invoiceRepository.findByContractIdOrderByUploadedAtDesc(acmeContract.getId())).hasSize(1);

        upload(adminToken).andExpect(jsonPath("$[0].status").value("DUPLICATE"));
        assertThat(invoiceRepository.findByContractIdOrderByUploadedAtDesc(acmeContract.getId())).hasSize(1);
    }

    @Test
    @DisplayName("lets the contract's responsabile place it, and never a colleague: nothing stored for them")
    void respectsTheManagersScope() throws Exception {
        upload(colleagueManagerToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("NO_CONTRACT"))
                .andExpect(jsonPath("$[0].contractId").doesNotExist());
        assertThat(invoiceRepository.findByContractIdOrderByUploadedAtDesc(acmeContract.getId())).isEmpty();

        upload(ownerManagerToken).andExpect(jsonPath("$[0].status").value("ASSIGNED"));
    }

    @Test
    @DisplayName("never reaches another organization's supplier or contract")
    void staysInTheOrganization() throws Exception {
        upload(otherOrgAdminToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("NO_CONTRACT"))
                .andExpect(jsonPath("$[0].counterpartyId").doesNotExist());
        assertThat(invoiceRepository.findByContractIdOrderByUploadedAtDesc(acmeContract.getId())).isEmpty();
    }

    @Test
    @DisplayName("refuses a file that is not an invoice batch with the user's words")
    void refusesAnotherKind() throws Exception {
        mockMvc.perform(multipart("/invoices/batch")
                        .file(new MockMultipartFile("files", "contratto.pdf", "application/pdf", "%PDF-1.4".getBytes()))
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Carica file .zip, .xml o .p7m")));
    }
}
