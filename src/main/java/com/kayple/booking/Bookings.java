package com.kayple.booking;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class Bookings {
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    static final List<Integer> HOURS = List.of(10, 11, 13, 14, 15, 16, 17);
    private static final DateTimeFormatter SMS_DATE = DateTimeFormatter.ofPattern("M월 d일(E)", Locale.KOREAN);

    private final JdbcTemplate db;
    private final Clock clock;

    Bookings(JdbcTemplate db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    record Slot(int hour, String status) {}
    record SlotCalendar(LocalDate today, LocalDate date, List<Slot> slots) {}
    record Reservation(String id, LocalDate date, int hour, String name, String phone) {}
    record AdminReservation(Reservation reservation, boolean cancelled, String bookingSms, String cancellationSms) {}

    SlotCalendar slots(LocalDate requestedDate) {
        ZonedDateTime now = ZonedDateTime.now(clock.withZone(SEOUL));
        LocalDate today = now.toLocalDate();
        LocalDate day = requestedDate == null ? today : requestedDate;
        checkWindow(day, today);
        List<Integer> occupied = db.queryForList("""
                SELECT booking_hour FROM reservation WHERE booking_day = ? AND active_slot = 1
                """, Integer.class, day);
        List<Slot> slots = HOURS.stream().map(hour -> {
            if (occupied.contains(hour)) return new Slot(hour, "BOOKED");
            return new Slot(hour, inFuture(day, hour, now) ? "OPEN" : "PAST");
        }).toList();
        return new SlotCalendar(today, day, slots);
    }

    @Transactional
    public Reservation create(LocalDate day, Integer hour, String rawName, String rawPhone) {
        ZonedDateTime now = ZonedDateTime.now(clock.withZone(SEOUL));
        checkWindow(day, now.toLocalDate());
        if (hour == null || !HOURS.contains(hour) || !inFuture(day, hour, now)) {
            throw new Problem(HttpStatus.BAD_REQUEST, "hour", "예약 가능한 시간을 선택해 주세요.");
        }
        String name = rawName == null ? "" : rawName.strip();
        if (name.length() < 2 || name.length() > 50 || name.codePoints().anyMatch(Character::isISOControl)) {
            throw new Problem(HttpStatus.BAD_REQUEST, "name", "이름을 2~50자로 입력해 주세요.");
        }
        String phone = phone(rawPhone);
        Reservation reservation = new Reservation(UUID.randomUUID().toString(), day, hour, name, phone);
        try {
            db.update("""
                    INSERT INTO reservation (id, booking_day, booking_hour, customer_name, phone)
                    VALUES (?, ?, ?, ?, ?)
                    """, reservation.id(), day, hour, name, phone);
        } catch (DuplicateKeyException e) {
            throw new Problem(HttpStatus.CONFLICT, "hour", "이미 예약된 시간입니다. 다른 시간을 선택해 주세요.");
        }
        queueSms(reservation, "BOOKED", "예약되었습니다.");
        return reservation;
    }

    List<Reservation> lookup(String rawPhone) {
        return db.query("""
                SELECT * FROM reservation WHERE phone = ? AND cancelled = FALSE ORDER BY booking_day, booking_hour
                """, (row, index) -> reservation(row), phone(rawPhone));
    }

    @Transactional
    public void cancel(UUID id, String rawPhone) {
        String phone = phone(rawPhone);
        List<Reservation> matches = db.query("""
                SELECT * FROM reservation WHERE id = ? AND phone = ? FOR UPDATE
                """, (row, index) -> reservation(row), id.toString(), phone);
        if (matches.isEmpty()) throw new Problem(HttpStatus.NOT_FOUND, null, "예약을 찾을 수 없습니다.");
        int updated = db.update("UPDATE reservation SET cancelled = TRUE WHERE id = ? AND cancelled = FALSE", id.toString());
        if (updated == 1) queueSms(matches.get(0), "CANCELLED", "취소되었습니다.");
    }

    List<AdminReservation> byDate(LocalDate day) {
        return db.query("""
                SELECT r.*, booked.status AS booking_sms, cancelled.status AS cancellation_sms
                FROM reservation r
                LEFT JOIN sms_outbox booked ON booked.reservation_id = r.id AND booked.event_type = 'BOOKED'
                LEFT JOIN sms_outbox cancelled ON cancelled.reservation_id = r.id AND cancelled.event_type = 'CANCELLED'
                WHERE r.booking_day = ? ORDER BY r.booking_hour, r.cancelled, r.id
                """, (row, index) -> new AdminReservation(reservation(row), row.getBoolean("cancelled"),
                row.getString("booking_sms"), row.getString("cancellation_sms")), day);
    }

    private void queueSms(Reservation booking, String event, String verb) {
        String id = UUID.randomUUID().toString();
        String text = "[케이플 상담] %s %02d:00 상담이 %s (발송번호 %s)"
                .formatted(booking.date().format(SMS_DATE), booking.hour(), verb, id);
        db.update("""
                INSERT INTO sms_outbox (id, reservation_id, event_type, phone, body, next_attempt_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, id, booking.id(), event, booking.phone(), text, SmsWorker.utc(clock.instant()));
    }

    private static Reservation reservation(ResultSet row) throws SQLException {
        return new Reservation(row.getString("id"), row.getObject("booking_day", LocalDate.class),
                row.getInt("booking_hour"), row.getString("customer_name"), row.getString("phone"));
    }

    private static String phone(String raw) {
        String phone = raw == null ? "" : raw.strip().replaceAll("[ -]", "");
        if (!phone.matches("010[0-9]{8}")) {
            throw new Problem(HttpStatus.BAD_REQUEST, "phone", "010으로 시작하는 휴대폰 번호를 입력해 주세요.");
        }
        return phone;
    }

    private static void checkWindow(LocalDate day, LocalDate today) {
        if (day == null || day.isBefore(today) || day.isAfter(today.plusDays(6))) {
            throw new Problem(HttpStatus.BAD_REQUEST, "date", "오늘부터 7일 이내의 날짜를 선택해 주세요.");
        }
    }

    private static boolean inFuture(LocalDate day, int hour, ZonedDateTime now) {
        return day.atTime(hour, 0).atZone(SEOUL).isAfter(now);
    }
}
