package com.amanxdeep.wallet;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:wallet-tests;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class IdempotencyTests {
    private static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    @Autowired
    private MockMvc mvc;

    @Test
    void repeatsDepositResponseWithoutDepositingAgain() throws Exception {
        long account = createAccount();
        String key = newKey();

        expectNoContent(mvc.perform(deposit(account, 20).header(IDEMPOTENCY_KEY, key)));
        expectNoContent(mvc.perform(deposit(account, 20).header(IDEMPOTENCY_KEY, key)));

        assertThat(balance(account)).isEqualTo(20);
    }

    @Test
    void repeatsTransferResponseWithoutTransferringAgain() throws Exception {
        long sender = createAccount();
        long recipient = createAccount();
        String key = newKey();
        expectNoContent(mvc.perform(deposit(sender, 100)));

        expectNoContent(mvc.perform(transfer(sender, recipient, 20).header(IDEMPOTENCY_KEY, key)));
        expectNoContent(mvc.perform(transfer(sender, recipient, 20).header(IDEMPOTENCY_KEY, key)));

        assertThat(balance(sender)).isEqualTo(80);
        assertThat(balance(recipient)).isEqualTo(20);
    }

    @Test
    void rejectsKeyReuseWithChangedPayloadOrOperation() throws Exception {
        long sender = createAccount();
        long recipient = createAccount();
        String depositKey = newKey();
        String transferKey = newKey();
        expectNoContent(mvc.perform(deposit(sender, 100).header(IDEMPOTENCY_KEY, depositKey)));
        expectNoContent(mvc.perform(transfer(sender, recipient, 20).header(IDEMPOTENCY_KEY, transferKey)));

        mvc.perform(deposit(sender, 101).header(IDEMPOTENCY_KEY, depositKey)).andExpect(status().isConflict());
        mvc.perform(transfer(sender, recipient, 21).header(IDEMPOTENCY_KEY, transferKey))
                .andExpect(status().isConflict());
        mvc.perform(transfer(sender, recipient, 20).header(IDEMPOTENCY_KEY, depositKey))
                .andExpect(status().isConflict());

        assertThat(balance(sender)).isEqualTo(80);
        assertThat(balance(recipient)).isEqualTo(20);
    }

    @Test
    void failedTransferDoesNotReserveTheKey() throws Exception {
        long sender = createAccount();
        long recipient = createAccount();
        String key = newKey();
        expectNoContent(mvc.perform(deposit(sender, 20)));

        mvc.perform(transfer(sender, recipient, 21).header(IDEMPOTENCY_KEY, key)).andExpect(status().isConflict());
        expectNoContent(mvc.perform(transfer(sender, recipient, 10).header(IDEMPOTENCY_KEY, key)));

        assertThat(balance(sender)).isEqualTo(10);
        assertThat(balance(recipient)).isEqualTo(10);
    }

    @Test
    void onlyAcceptsNonblankKeysUpTo128Characters() throws Exception {
        long sender = createAccount();
        long recipient = createAccount();
        expectNoContent(mvc.perform(deposit(sender, 20)));

        for (String invalidKey : new String[]{"", "  ", "x".repeat(129)}) {
            mvc.perform(deposit(sender, 5).header(IDEMPOTENCY_KEY, invalidKey)).andExpect(status().isBadRequest());
            mvc.perform(transfer(sender, recipient, 5).header(IDEMPOTENCY_KEY, invalidKey))
                    .andExpect(status().isBadRequest());
        }
        String longestKey = newKey().repeat(4).substring(0, 128);
        expectNoContent(mvc.perform(deposit(sender, 5).header(IDEMPOTENCY_KEY, longestKey)));

        assertThat(balance(sender)).isEqualTo(25);
        assertThat(balance(recipient)).isZero();
    }

    @Test
    void concurrentRequestsWithTheSameKeyBothSucceedWithOneEffect() throws Exception {
        long sender = createAccount();
        long recipient = createAccount();
        String key = newKey();
        expectNoContent(mvc.perform(deposit(sender, 100)));

        CyclicBarrier requestsReady = new CyclicBarrier(2);
        RequestPostProcessor dispatchTogether = request -> {
            assertDoesNotThrow(() -> requestsReady.await(5, SECONDS));
            return request;
        };
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> mvc.perform(transfer(sender, recipient, 75)
                    .header(IDEMPOTENCY_KEY, key).with(dispatchTogether)));
            var second = workers.submit(() -> mvc.perform(transfer(sender, recipient, 75)
                    .header(IDEMPOTENCY_KEY, key).with(dispatchTogether)));
            expectNoContent(first.get(10, SECONDS));
            expectNoContent(second.get(10, SECONDS));
        } finally {
            workers.shutdownNow();
        }

        assertThat(balance(sender)).isEqualTo(25);
        assertThat(balance(recipient)).isEqualTo(75);
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }

    private static void expectNoContent(ResultActions result) throws Exception {
        result.andExpect(status().isNoContent()).andExpect(content().string(""));
    }

    private long createAccount() throws Exception {
        var response = mvc.perform(post("/accounts")).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.parse(response).<Number>read("$.accountId").longValue();
    }

    private long balance(long accountId) throws Exception {
        var response = mvc.perform(get("/accounts/{id}/balance", accountId)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.parse(response).<Number>read("$.balancePaise").longValue();
    }

    private static MockHttpServletRequestBuilder deposit(long accountId, long amount) {
        return post("/accounts/{id}/deposits", accountId).contentType(MediaType.APPLICATION_JSON)
                .content("{\"amountPaise\":%s}".formatted(amount));
    }

    private static MockHttpServletRequestBuilder transfer(long from, long to, long amount) {
        return post("/transfers").contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromAccountId\":%s,\"toAccountId\":%s,\"amountPaise\":%s}".formatted(from, to, amount));
    }
}
