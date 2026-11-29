package com.kayple.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:booking;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "app.admin.password=test-admin-secret", "app.sms.enabled=false"
})
@AutoConfigureMockMvc
class BookingFlowTest {
    private static final Instant NOW = Instant.parse("2026-11-29T00:00:00Z");
    private static final LocalDate DAY = LocalDate.of(2026, 11, 30);
    private static final String PHONE = "01012345678";

    @TestConfiguration
    static class FixedTime {
        @Bean @Primary Clock testClock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
    }

    @Autowired Bookings bookings;
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @BeforeEach
    void clearData() {
        db.update("DELETE FROM sms_outbox");
        db.update("DELETE FROM reservation");
    }

    @Test
    void concurrentRequestsYieldOneReservationAndOneSms() throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        Callable<HttpStatus> request = () -> {
            if (!start.await(4, TimeUnit.SECONDS)) throw new AssertionError("Request did not start");
            try {
                bookings.create(DAY, 10, "테스트", PHONE);
                return HttpStatus.CREATED;
            } catch (Problem problem) {
                return problem.status;
            }
        };
        try {
            var first = executor.submit(request);
            var second = executor.submit(request);
            start.countDown();
            assertThat(List.of(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(HttpStatus.CREATED, HttpStatus.CONFLICT);
        } finally {
            executor.shutdownNow();
        }
        assertThat(bookings.lookup(PHONE)).hasSize(1);
        assertThat(outboxCount()).isEqualTo(1);
    }

    @Test
    void repeatedCancellationQueuesOneMessageAndReopensSlot() {
        var original = bookings.create(DAY, 10, "테스트", PHONE);
        UUID id = UUID.fromString(original.id());
        bookings.cancel(id, PHONE);
        bookings.cancel(id, PHONE);
        assertThat(bookings.lookup(PHONE)).isEmpty();
        assertThat(outboxCount()).isEqualTo(2);
        assertThat(bookings.slots(DAY).slots().get(0).status()).isEqualTo("OPEN");
        assertThat(bookings.create(DAY, 10, "새 예약", PHONE).id()).isNotEqualTo(original.id());
    }

    @Test
    void temporaryFailureRetriesWithTheSameKeyAndBackoff() throws Exception {
        bookings.create(DAY, 11, "재시도", PHONE);
        var transport = mock(SmsTransport.class);
        var attempts = new ArrayList<SmsWorker.Event>();
        when(transport.send(any())).thenAnswer(call -> {
            attempts.add(call.getArgument(0));
            return attempts.size() == 1 ? new SmsTransport.Reply(503, "TEMPORARILY_UNAVAILABLE", "", 0)
                    : new SmsTransport.Reply(200, "", "message-1", 0);
        });
        worker(transport, NOW).runOne();
        assertThat(smsStatus()).isEqualTo("PENDING");
        worker(transport, NOW.plusSeconds(1)).runOne();
        assertThat(attempts).hasSize(1);
        worker(transport, NOW.plusSeconds(2)).runOne();
        assertThat(smsStatus()).isEqualTo("SENT");
        assertThat(attempts.get(1).id()).isEqualTo(attempts.get(0).id());
        assertThat(attempts.get(1).body()).isEqualTo(attempts.get(0).body());
    }

    @Test
    void ambiguousTimeoutUsesProviderReceipt() throws Exception {
        bookings.create(DAY, 13, "응답 지연", PHONE);
        var transport = mock(SmsTransport.class);
        when(transport.send(any())).thenReturn(new SmsTransport.Reply(504, "GATEWAY_TIMEOUT", "", 0));
        when(transport.receipt(any())).thenReturn(Optional.of("message-504"));
        worker(transport, NOW).runOne();
        assertThat(smsStatus()).isEqualTo("SENT");
        assertThat(db.queryForObject("SELECT message_id FROM sms_outbox", String.class)).isEqualTo("message-504");
    }

    @Test
    void blockedRecipientIsShownAsFailed() throws Exception {
        bookings.create(DAY, 14, "수신 거부", PHONE);
        var transport = mock(SmsTransport.class);
        when(transport.send(any())).thenReturn(new SmsTransport.Reply(400, "RECIPIENT_BLOCKED", "", 0));
        worker(transport, NOW).runOne();
        assertThat(bookings.byDate(DAY).get(0).bookingSms()).isEqualTo("FAILED");
    }

    @Test
    void adminListRequiresAnAuthenticatedSession() throws Exception {
        String list = "/api/admin/reservations?date=" + DAY;
        mvc.perform(get(list)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/admin/login").contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        var csrfResponse = mvc.perform(get("/api/csrf")).andExpect(status().isOk()).andReturn();
        var session = (MockHttpSession) csrfResponse.getRequest().getSession(false);
        var csrf = json.readTree(csrfResponse.getResponse().getContentAsString());
        mvc.perform(post("/api/admin/login").session(session).header(csrf.path("header").asText(), csrf.path("token").asText())
                        .contentType("application/json").content("{\"username\":\"admin\",\"password\":\"test-admin-secret\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(get(list).session(session)).andExpect(status().isOk());
    }

    private int outboxCount() {
        return db.queryForObject("SELECT COUNT(*) FROM sms_outbox", Integer.class);
    }

    private String smsStatus() {
        return db.queryForObject("SELECT status FROM sms_outbox", String.class);
    }

    private SmsWorker worker(SmsTransport transport, Instant instant) {
        return new SmsWorker(db, transport, Clock.fixed(instant, ZoneOffset.UTC));
    }
}
