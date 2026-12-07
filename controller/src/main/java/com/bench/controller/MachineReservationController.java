package com.bench.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Validator;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.io.IOException;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api")
class MachineReservationController {
    private static final Logger logger = LoggerFactory.getLogger(MachineReservationController.class);
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Validator validator;

    MachineReservationController(JdbcTemplate db, ObjectMapper json, Validator validator) {
        this.db = db;
        this.json = StrictJson.copy(json);
        this.validator = validator;
    }

    record ReservationInput(@NotBlank @Size(max = 120) String purpose) {}
    record Reservation(UUID id, UUID machineId, String purpose, String actor, String createdAt) {}

    @GetMapping("/machine-reservations")
    List<Reservation> list() {
        return db.query("SELECT id, machine_id, purpose, actor, created_at FROM machine_reservations ORDER BY created_at, id",
                (rs, row) -> new Reservation(rs.getObject("id", UUID.class), rs.getObject("machine_id", UUID.class),
                        rs.getString("purpose"), rs.getString("actor"), rs.getString("created_at")));
    }

    @PostMapping(value = "/machines/{machineId}/reservations", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    ResponseEntity<Reservation> reserve(@PathVariable UUID machineId, HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(4097);
        if (body.length > 4096) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Reservation exceeds 4 KiB");
        ReservationInput input;
        try {
            input = json.readValue(body, ReservationInput.class);
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid reservation JSON or unsupported field", e);
        }
        if (input == null || !validator.validate(input).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Reservation purpose must contain 1-120 characters");
        }
        List<UUID> machines = db.query("SELECT id FROM machines WHERE id = ? FOR UPDATE",
                (rs, row) -> rs.getObject(1, UUID.class), machineId);
        if (machines.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Machine not found");
        String actor = SecurityContextHolder.getContext().getAuthentication().getName();
        Reservation reservation = new Reservation(UUID.randomUUID(), machineId, input.purpose(), actor, Instant.now().toString());
        try {
            db.update("INSERT INTO machine_reservations (id, machine_id, purpose, actor, created_at) VALUES (?, ?, ?, ?, ?)",
                    reservation.id(), machineId, reservation.purpose(), actor, reservation.createdAt());
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Machine is already reserved", e);
        }
        logger.info("Machine reservation actor={} machine={} reservation={} action=create", actor, machineId, reservation.id());
        return ResponseEntity.status(HttpStatus.CREATED).body(reservation);
    }

    @DeleteMapping("/machines/{machineId}/reservations/{reservationId}")
    ResponseEntity<Void> release(@PathVariable UUID machineId, @PathVariable UUID reservationId) {
        int rows = db.update("DELETE FROM machine_reservations WHERE machine_id = ? AND id = ?", machineId, reservationId);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Reservation not found");
        String actor = SecurityContextHolder.getContext().getAuthentication().getName();
        logger.info("Machine reservation actor={} machine={} reservation={} outcome=released", actor, machineId, reservationId);
        return ResponseEntity.noContent().build();
    }
}
