package com.amanxdeep.wallet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.ArrayList;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:wallet-tests;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class ConcurrencyTests {
    @Autowired
    private WalletService wallet;

    @Test
    void concurrentTransfersInBothDirectionsPreserveEveryPaise() throws InterruptedException {
        long first = wallet.createAccount();
        long second = wallet.createAccount();
        wallet.deposit(first, 1_000);
        wallet.deposit(second, 1_000);

        int pairs = 4;
        var start = new CyclicBarrier(2 * pairs);
        var tasks = new ArrayList<Callable<Void>>();
        for (int i = 0; i < pairs; i++) {
            tasks.add(transfers(start, first, second, 2));
            tasks.add(transfers(start, second, first, 1));
        }

        var workers = Executors.newFixedThreadPool(tasks.size());
        try {
            var results = workers.invokeAll(tasks, 30, SECONDS);
            assertAll(results.stream().map(result -> (Executable) result::get));
        } finally {
            workers.shutdownNow();
        }

        long firstBalance = wallet.balance(first);
        long secondBalance = wallet.balance(second);
        assertThat(firstBalance + secondBalance).isEqualTo(2_000);
        assertThat(firstBalance).isNotNegative().isEqualTo(600);
        assertThat(secondBalance).isNotNegative().isEqualTo(1_400);
    }

    private Callable<Void> transfers(CyclicBarrier start, long from, long to, long amount) {
        return () -> {
            start.await(5, SECONDS);
            for (int i = 0; i < 100; i++) {
                wallet.transfer(from, to, amount);
            }
            return null;
        };
    }
}
