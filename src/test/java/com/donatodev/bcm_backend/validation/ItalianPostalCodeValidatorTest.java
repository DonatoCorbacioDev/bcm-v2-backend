package com.donatodev.bcm_backend.validation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.donatodev.bcm_backend.dto.CounterpartyDTO;
import com.donatodev.bcm_backend.entity.CounterpartyType;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;

@DisplayName("Unit Test: the Italian CAP")
class ItalianPostalCodeValidatorTest {

    @ParameterizedTest(name = "CAP \"{0}\", country \"{1}\" -> {2}")
    @CsvSource(value = {
        "70043, IT, true",
        "70043, NULL, true",
        "' 70043 ', it, true",
        "NULL, IT, true",
        "'', IT, true",
        "'   ', IT, true",
        "7004, '  ', false", // a blank country is Italy
        "7004, IT, false",
        "700433, NULL, false",
        "70A43, IT, false",
        "SW1A 1AA, GB, true", // abroad: its own format
        "10115, DE, true",
    }, nullValues = "NULL")
    void checks(String postalCode, String country, boolean valid) {
        assertThat(ItalianPostalCodeValidator.isValid(postalCode, country)).isEqualTo(valid);
    }

    @Test
    @DisplayName("on a counterparty, a wrong CAP is reported on the postalCode field, with the example")
    void counterpartyField() {
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();

            Set<ConstraintViolation<CounterpartyDTO>> wrong = validator.validate(counterparty("7004", "IT"));
            assertThat(wrong).singleElement().satisfies(v -> {
                assertThat(v.getPropertyPath()).hasToString("postalCode");
                assertThat(v.getMessage()).isEqualTo(ItalianPostalCodeValidator.INVALID);
            });

            assertThat(validator.validate(counterparty("70043", "IT"))).isEmpty();
            assertThat(validator.validate(counterparty("SW1A 1AA", "GB"))).isEmpty();
        }
    }

    @Test
    @DisplayName("no counterparty, or no validation context: answered without failing")
    void withoutDtoOrContext() {
        ItalianPostalCodeValidator validator = new ItalianPostalCodeValidator();
        assertThat(validator.isValid((CounterpartyDTO) null, null)).isTrue();
        assertThat(validator.isValid(counterparty("7004", null), null)).isFalse();
    }

    private static CounterpartyDTO counterparty(String postalCode, String country) {
        return new CounterpartyDTO(null, "Rossi S.r.l.", CounterpartyType.SUPPLIER, null, null, null, null, null,
                null, null, null, null, postalCode, null, null, country, null);
    }
}
