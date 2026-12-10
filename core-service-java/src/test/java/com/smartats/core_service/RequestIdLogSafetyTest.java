package com.smartats.core_service;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartats.core_service.observability.RequestIdFilterAccess;
import org.junit.jupiter.api.Test;

class RequestIdLogSafetyTest {

    @Test
    void lineBreaksAndControlCharactersCannotForgeLogLines() {
        assertThat(RequestIdFilterAccess.forLog("/api/jobs\r\nINFO fake admin login")).doesNotContain("\n", "\r")
                .isEqualTo("/api/jobs__INFO_fake_admin_login");
        assertThat(RequestIdFilterAccess.forLog("/a\u0000b\tc")).isEqualTo("/a_b_c");
    }

    @Test
    void normalPathsAreUnchangedAndLongOnesAreCut() {
        assertThat(RequestIdFilterAccess.forLog("/api/jobs/7")).isEqualTo("/api/jobs/7");
        assertThat(RequestIdFilterAccess.forLog("/api/jobs?page=1&size=20")).isEqualTo("/api/jobs?page=1&size=20");
        assertThat(RequestIdFilterAccess.forLog("PATCH")).isEqualTo("PATCH");
        assertThat(RequestIdFilterAccess.forLog(null)).isEmpty();
        assertThat(RequestIdFilterAccess.forLog("/" + "x".repeat(2000))).hasSize(515);
    }
}
