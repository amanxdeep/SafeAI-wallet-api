package com.amanxdeep.wallet;

import java.net.URI;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class WalletController {
    record Balance(long accountId, long balancePaise) {}
    record Deposit(long amountPaise) {}
    record Transfer(long fromAccountId, long toAccountId, long amountPaise) {}

    private final WalletService wallet;

    WalletController(WalletService wallet) {
        this.wallet = wallet;
    }

    @PostMapping("/accounts")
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
    ResponseEntity<Void> deposit(@PathVariable long id, @RequestBody Deposit deposit) {
        wallet.deposit(id, deposit.amountPaise());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/transfers")
    ResponseEntity<Void> transfer(@RequestBody Transfer transfer) {
        wallet.transfer(transfer.fromAccountId(), transfer.toAccountId(), transfer.amountPaise());
        return ResponseEntity.noContent().build();
    }
}
