package com.amanxdeep.wallet;

import java.net.URI;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
class WalletController {
    record Balance(long accountId, long balancePaise) {}
    record Deposit(long amountPaise) {}
    record Transfer(long fromAccountId, long toAccountId, long amountPaise) {}

    private final WalletService wallet;
    private final Idempotency idempotency;

    WalletController(WalletService wallet, Idempotency idempotency) {
        this.wallet = wallet;
        this.idempotency = idempotency;
    }

    @PostMapping(value = "/accounts", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Balance> createAccount() {
        long id = wallet.createAccount();
        return ResponseEntity.created(URI.create("/accounts/" + id + "/balance"))
                .body(new Balance(id, 0));
    }

    @GetMapping("/accounts/{id}/balance")
    Balance balance(@PathVariable long id) {
        return new Balance(id, wallet.balance(id));
    }

    @PostMapping("/accounts/{id}/deposits")
    ResponseEntity<Void> deposit(@PathVariable long id, @RequestBody Deposit deposit,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        long amount = deposit.amountPaise();
        return idempotency.execute(key, "deposit:" + id + ":" + amount,
                () -> wallet.deposit(id, amount));
    }

    @PostMapping("/transfers")
    ResponseEntity<Void> transfer(@RequestBody Transfer transfer,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        long from = transfer.fromAccountId();
        long to = transfer.toAccountId();
        long amount = transfer.amountPaise();
        return idempotency.execute(key, "transfer:" + from + ":" + to + ":" + amount,
                () -> wallet.transfer(from, to, amount));
    }
}
