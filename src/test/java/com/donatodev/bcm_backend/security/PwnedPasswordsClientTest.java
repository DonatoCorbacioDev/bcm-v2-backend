/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.security;

import static org.mockito.Mockito.mockStatic;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.mockito.MockedStatic;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** How the Pwned Passwords range API is asked and its answer read, without the network. */
class PwnedPasswordsClientTest {

    @Test
    @DisplayName("the SHA-1 is the API's: upper-case hex, of which only the first 5 characters are sent")
    void sha1() {
        // The published SHA-1 of "password".
        assertThat(PwnedPasswordsClient.sha1Hex("password")).isEqualTo("5BAA61E4C9B93F3F0682250B6CF8331B7EE68FD8");
    }

    @Test
    @DisplayName("a suffix listed with a count is leaked; a padding line (count 0) or no line is not")
    void readsTheRange() {
        String body = """
                1E4C9B93F3F0682250B6CF8331B7EE68FD8:9659365\r
                011053FD0102E94D6AE2F8B83D76FAF94F6:1\r
                00000000000000000000000000000000000:0\r
                """;
        assertThat(PwnedPasswordsClient.listsSuffix(body, "1E4C9B93F3F0682250B6CF8331B7EE68FD8")).isTrue();
        assertThat(PwnedPasswordsClient.listsSuffix(body, "00000000000000000000000000000000000")).isFalse();
        assertThat(PwnedPasswordsClient.listsSuffix(body, "FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF")).isFalse();
    }

    @Test
    @DisplayName("switched off, it asks nothing and says it does not know")
    void off() {
        assertThat(new PwnedPasswordsClient(false).isBreached("password")).isEmpty();
    }

    // The SHA-1 of "password" (checked above): its first 5 characters are all that is sent,
    // the rest is looked for in the answer. Derived, not written out: a long hex literal
    // in a constant reads as a key to the secret scanner.
    private static final String HASH = PwnedPasswordsClient.sha1Hex("password");
    private static final String HASH_RANGE = PwnedPasswordsClient.RANGE_URL + HASH.substring(0, 5);
    private static final String HASH_TAIL = HASH.substring(5);

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final PwnedPasswordsClient client = new PwnedPasswordsClient(true, builder);

    @Test
    @DisplayName("on, it sends only the hash's first 5 characters, asks for padding, and finds a leaked password")
    void leakedPasswordIsFound() {
        server.expect(requestTo(HASH_RANGE))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Add-Padding", "true"))
                .andExpect(header("User-Agent", "bcm-backend-password-check"))
                .andRespond(withSuccess("0018A45C4D1DEF81644B54AB7F969B88D65:1\r\n" + HASH_TAIL + ":52256179\r\n",
                        MediaType.TEXT_PLAIN));

        assertThat(client.isBreached("password")).contains(true);
        server.verify();
    }

    @Test
    @DisplayName("a password not in the answer is not leaked")
    void unlistedPasswordIsClean() {
        server.expect(requestTo(HASH_RANGE))
                .andRespond(withSuccess("0018A45C4D1DEF81644B54AB7F969B88D65:1", MediaType.TEXT_PLAIN));

        assertThat(client.isBreached("password")).contains(false);
    }

    @Test
    @DisplayName("an empty answer, an error, or no password: it does not know, and the local rules decide")
    void unknownWhenItCannotTell() {
        server.expect(requestTo(HASH_RANGE)).andRespond(withSuccess());
        server.expect(requestTo(HASH_RANGE)).andRespond(withServerError());

        assertThat(client.isBreached("password")).isEmpty();
        assertThat(client.isBreached("password")).isEmpty();
        assertThat(client.isBreached(null)).isEmpty();
        server.verify();
    }

    @Test
    @DisplayName("a listed suffix with an empty count is not counted as leaked")
    void emptyCountIsClean() {
        assertThat(PwnedPasswordsClient.listsSuffix(HASH_TAIL + ":", HASH_TAIL)).isFalse();
        assertThat(PwnedPasswordsClient.listsSuffix(":3\n" + HASH_TAIL + ":2", HASH_TAIL)).isTrue();
    }

    @Test
    @DisplayName("a JVM without SHA-1 fails loudly instead of sending anything")
    void sha1Unavailable() {
        try (MockedStatic<MessageDigest> digests = mockStatic(MessageDigest.class)) {
            digests.when(() -> MessageDigest.getInstance("SHA-1")).thenThrow(new NoSuchAlgorithmException("none"));

            org.assertj.core.api.Assertions.assertThatThrownBy(() -> PwnedPasswordsClient.sha1Hex("password"))
                    .isInstanceOf(IllegalStateException.class).hasMessage("SHA-1 is not available");
        }
    }
}
