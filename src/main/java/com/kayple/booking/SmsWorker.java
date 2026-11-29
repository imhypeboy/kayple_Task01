package com.kayple.booking;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.sms.enabled", havingValue = "true")
class SmsWorker {
    private static final Duration RETRY_WINDOW = Duration.ofHours(24).minusMinutes(5);
    private final JdbcTemplate db;
    private final SmsTransport transport;
    private final Clock clock;

    SmsWorker(JdbcTemplate db, SmsTransport transport, Clock clock) {
        this.db = db;
        this.transport = transport;
        this.clock = clock;
    }

    record Event(String id, String phone, String body, int attempts, Instant firstAttempt, String lease) {}

    @Scheduled(fixedDelay = 500)
    void runOne() {
        Instant now = clock.instant();
        List<String> ready = db.queryForList("""
                SELECT id FROM sms_outbox WHERE status = 'PENDING' AND next_attempt_at <= ?
                AND (lease_until IS NULL OR lease_until <= ?) ORDER BY next_attempt_at, id LIMIT 1
                """, String.class, utc(now), utc(now));
        if (ready.isEmpty()) return;

        String id = ready.get(0);
        String lease = UUID.randomUUID().toString();
        int acquired = db.update("""
                UPDATE sms_outbox SET lease_until = ?, lease_token = ?, attempts = attempts + 1,
                first_attempt_at = COALESCE(first_attempt_at, ?)
                WHERE id = ? AND status = 'PENDING' AND next_attempt_at <= ?
                AND (lease_until IS NULL OR lease_until <= ?)
                """, utc(now.plusSeconds(45)), lease, utc(now), id, utc(now), utc(now));
        if (acquired == 0) return;

        Event event = db.queryForObject("SELECT * FROM sms_outbox WHERE id = ?", (row, index) -> new Event(
                id, row.getString("phone"), row.getString("body"), row.getInt("attempts"),
                row.getObject("first_attempt_at", LocalDateTime.class).toInstant(ZoneOffset.UTC), lease), id);
        deliver(event);
    }

    private void deliver(Event event) {
        Instant deadline = event.firstAttempt().plus(RETRY_WINDOW);
        try {
            if (!clock.instant().isBefore(deadline)) {
                Optional<String> receipt = transport.receipt(event);
                finish(event, receipt.isPresent() ? "SENT" : "FAILED", receipt.orElse(null),
                        receipt.isPresent() ? null : "RETRY_WINDOW_EXPIRED");
                return;
            }

            SmsTransport.Reply reply = transport.send(event);
            if (reply.status() == 200 && !reply.messageId().isBlank()) {
                finish(event, "SENT", reply.messageId(), null);
                return;
            }
            String error = reply.error().isBlank() ? "HTTP_" + reply.status() : reply.error();
            if (reply.status() == 504 || reply.status() == 200) {
                Optional<String> receipt = transport.receipt(event);
                if (receipt.isPresent()) {
                    finish(event, "SENT", receipt.get(), null);
                    return;
                }
            }
            if (reply.status() == 200 || reply.status() == 429 || reply.status() >= 500
                    || (reply.status() == 409 && "IN_PROGRESS".equals(reply.error()))) {
                retry(event, deadline, reply.retryAfter(), error);
            } else {
                finish(event, "FAILED", null, error);
            }
        } catch (IOException e) {
            retry(event, deadline, 0, "TRANSPORT_ERROR");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void retry(Event event, Instant deadline, long retryAfter, String error) {
        Instant now = clock.instant();
        if (!now.isBefore(deadline)) {
            finish(event, "FAILED", null, "RETRY_WINDOW_EXPIRED");
            return;
        }
        long backoff = Math.min(900, 2L << Math.min(9, event.attempts() - 1));
        Instant next = now.plusSeconds(Math.max(backoff, retryAfter));
        db.update("""
                UPDATE sms_outbox SET next_attempt_at = ?, last_error = ?, lease_until = NULL, lease_token = NULL
                WHERE id = ? AND lease_token = ?
                """, utc(next.isBefore(deadline) ? next : deadline), error, event.id(), event.lease());
    }

    private void finish(Event event, String status, String messageId, String error) {
        db.update("""
                UPDATE sms_outbox SET status = ?, message_id = ?, last_error = ?, lease_until = NULL, lease_token = NULL
                WHERE id = ? AND lease_token = ?
                """, status, messageId, error, event.id(), event.lease());
    }

    static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
