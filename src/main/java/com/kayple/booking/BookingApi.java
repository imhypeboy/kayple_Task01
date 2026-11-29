package com.kayple.booking;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/api")
class BookingApi {
    private final Bookings bookings;

    BookingApi(Bookings bookings) {
        this.bookings = bookings;
    }

    record BookingInput(LocalDate date, Integer hour, String name, String phone) {}
    record PhoneInput(String phone) {}

    @GetMapping("/csrf")
    Map<String, String> csrf(CsrfToken csrf) {
        return Map.of("header", csrf.getHeaderName(), "token", csrf.getToken());
    }

    @GetMapping("/slots")
    Bookings.SlotCalendar slots(@RequestParam(required = false) LocalDate date) {
        return bookings.slots(date);
    }

    @PostMapping("/reservations")
    @ResponseStatus(HttpStatus.CREATED)
    Bookings.Reservation create(@RequestBody BookingInput input) {
        return bookings.create(input.date(), input.hour(), input.name(), input.phone());
    }

    @PostMapping("/reservations/lookup")
    List<Bookings.Reservation> lookup(@RequestBody PhoneInput input) {
        return bookings.lookup(input.phone());
    }

    @PostMapping("/reservations/{id}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(@PathVariable UUID id, @RequestBody PhoneInput input) {
        bookings.cancel(id, input.phone());
    }

    @GetMapping("/admin/reservations")
    List<Bookings.AdminReservation> admin(@RequestParam LocalDate date) {
        return bookings.byDate(date);
    }
}

class Problem extends RuntimeException {
    final HttpStatus status;
    final String field;

    Problem(HttpStatus status, String field, String message) {
        super(message);
        this.status = status;
        this.field = field;
    }
}

@RestControllerAdvice
class BookingErrors {
    record ErrorBody(String message, String field) {}

    @ExceptionHandler(Problem.class)
    ResponseEntity<ErrorBody> problem(Problem problem) {
        return ResponseEntity.status(problem.status).body(new ErrorBody(problem.getMessage(), problem.field));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    ErrorBody malformed() {
        return new ErrorBody("입력 형식을 확인해 주세요.", null);
    }
}
