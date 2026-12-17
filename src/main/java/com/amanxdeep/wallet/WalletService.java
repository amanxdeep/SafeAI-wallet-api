package com.amanxdeep.wallet;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.NOT_FOUND;

@Service
class WalletService {
    private final JdbcClient db;

    WalletService(JdbcClient db) {
        this.db = db;
    }

    long createAccount() {
        var keys = new GeneratedKeyHolder();
        db.sql("INSERT INTO accounts DEFAULT VALUES").update(keys, "id");
        return keys.getKey().longValue();
    }

    long balance(long id) {
        return readBalance(id, false);
    }

    @Transactional
    public void deposit(long id, long amount) {
        checkAmount(amount);
        long balance = readBalance(id, true);
        setBalance(id, credit(balance, amount));
    }

    @Transactional
    public void transfer(long from, long to, long amount) {
        checkAmount(amount);
        if (from == to) {
            throw new ResponseStatusException(BAD_REQUEST, "Accounts must be different");
        }

        // In H2, SELECT FOR UPDATE waits for competing writers, then rereads the locked row.
        // Locks last until commit or rollback. Taking them in ascending account ID order
        // prevents opposite-direction transfers from deadlocking.
        long first = readBalance(Math.min(from, to), true);
        long second = readBalance(Math.max(from, to), true);
        long source = from < to ? first : second;
        long destination = from < to ? second : first;
        if (source < amount) {
            throw new ResponseStatusException(CONFLICT, "Insufficient funds");
        }
        setBalance(from, source - amount);
        setBalance(to, credit(destination, amount));
    }

    private long readBalance(long id, boolean lock) {
        if (id <= 0) {
            throw new ResponseStatusException(BAD_REQUEST, "Account ID must be positive");
        }
        return db.sql("SELECT balance_paise FROM accounts WHERE id = ?" + (lock ? " FOR UPDATE" : ""))
                .param(id).query(Long.class).optional()
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "Account " + id + " not found"));
    }

    private void setBalance(long id, long balance) {
        db.sql("UPDATE accounts SET balance_paise = ? WHERE id = ?").params(balance, id).update();
    }

    private static void checkAmount(long amount) {
        if (amount <= 0) {
            throw new ResponseStatusException(BAD_REQUEST, "amountPaise must be positive");
        }
    }

    private static long credit(long balance, long amount) {
        if (balance > Long.MAX_VALUE - amount) {
            throw new ResponseStatusException(CONFLICT, "Balance would exceed the maximum");
        }
        return balance + amount;
    }
}
