package com.amanxdeep.wallet;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

class RestartTests {
    @Test
    void balancesAndIdempotencyKeysSurviveRestart(@TempDir Path directory) {
        String databaseUrl = "jdbc:h2:file:" + directory.resolve("wallet").toString().replace('\\', '/');
        var deposit = new WalletController.Deposit(100);
        String depositKey = "deposit-before-restart";
        String transferKey = "transfer-before-restart";
        WalletController.Transfer transfer;
        long sender;
        long recipient;

        try (var context = start(databaseUrl)) {
            var wallet = context.getBean(WalletController.class);
            sender = wallet.createAccount().getBody().accountId();
            recipient = wallet.createAccount().getBody().accountId();
            transfer = new WalletController.Transfer(sender, recipient, 35);
            assertThat(wallet.deposit(sender, deposit, depositKey).getStatusCode().value()).isEqualTo(204);
            assertThat(wallet.transfer(transfer, transferKey).getStatusCode().value()).isEqualTo(204);
        }

        try (var context = start(databaseUrl)) {
            var wallet = context.getBean(WalletController.class);
            assertThat(wallet.balance(sender).balancePaise()).isEqualTo(65);
            assertThat(wallet.balance(recipient).balancePaise()).isEqualTo(35);

            assertThat(wallet.deposit(sender, deposit, depositKey).getStatusCode().value()).isEqualTo(204);
            assertThat(wallet.transfer(transfer, transferKey).getStatusCode().value()).isEqualTo(204);
            assertThat(wallet.balance(sender).balancePaise()).isEqualTo(65);
            assertThat(wallet.balance(recipient).balancePaise()).isEqualTo(35);
        }
    }

    private static ConfigurableApplicationContext start(String databaseUrl) {
        return new SpringApplicationBuilder(SafeAiWalletApiApplication.class)
                .web(WebApplicationType.NONE)
                .run("--spring.datasource.url=" + databaseUrl);
    }
}
