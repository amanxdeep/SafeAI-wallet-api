package com.amanxdeep.wallet;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.NO_CONTENT;

@Component
class Idempotency {
    private record Result(String signature, int status) {}

    private final JdbcClient db;
    private final TransactionTemplate transactions;

    Idempotency(JdbcClient db, TransactionTemplate transactions) {
        this.db = db;
        this.transactions = transactions;
    }

    ResponseEntity<Void> execute(String key, String signature, Runnable action) {
        if (key == null) {
            action.run();
            return ResponseEntity.noContent().build();
        }
        if (key.isBlank() || key.length() > 128) {
            throw new ResponseStatusException(BAD_REQUEST,
                    "Idempotency-Key must be nonblank and at most 128 characters");
        }

        try {
            // A competing insert waits for the key and wallet changes to commit or roll back together.
            transactions.executeWithoutResult(tx -> {
                db.sql("INSERT INTO idempotency_keys (request_key, signature, status) VALUES (?, ?, ?)")
                        .params(key, signature, NO_CONTENT.value()).update();
                action.run();
            });
            return ResponseEntity.noContent().build();
        } catch (DuplicateKeyException duplicate) {
            Result previous = db.sql("SELECT signature, status FROM idempotency_keys WHERE request_key = ?")
                    .param(key).query(Result.class).optional().orElseThrow(() -> duplicate);
            if (!previous.signature().equals(signature)) {
                throw new ResponseStatusException(CONFLICT, "Idempotency-Key already used for a different request");
            }
            return ResponseEntity.status(previous.status()).build();
        }
    }
}
