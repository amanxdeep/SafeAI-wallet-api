package com.amanxdeep.wallet;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:wallet-tests;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class WalletApiTests {
    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void createsAccountsDepositsMoneyAndTransfersIt() throws Exception {
        long sender = createAccount();
        long recipient = createAccount();
        assertThat(balance(sender)).isZero();

        mvc.perform(deposit(sender, "1500")).andExpect(status().isNoContent());
        assertThat(balance(sender)).isEqualTo(1500);

        mvc.perform(transfer(sender, recipient, "400")).andExpect(status().isNoContent());
        assertThat(balance(sender)).isEqualTo(1100);
        assertThat(balance(recipient)).isEqualTo(400);
    }

    @Test
    void refusesAnOverdrawWithoutChangingEitherBalance() throws Exception {
        long sender = createAccount();
        long recipient = createAccount();
        mvc.perform(deposit(sender, "20")).andExpect(status().isNoContent());
        mvc.perform(deposit(recipient, "5")).andExpect(status().isNoContent());

        mvc.perform(transfer(sender, recipient, "21")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("Insufficient funds"));

        assertThat(balance(sender)).isEqualTo(20);
        assertThat(balance(recipient)).isEqualTo(5);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "10.5", "\"100\"", "null", "9223372036854775808"})
    void rejectsInvalidAmounts(String amount) throws Exception {
        long sender = createAccount();
        long recipient = createAccount();
        mvc.perform(deposit(sender, "10")).andExpect(status().isNoContent());

        mvc.perform(deposit(sender, amount)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isNotEmpty());
        mvc.perform(transfer(sender, recipient, amount)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isNotEmpty());

        assertThat(balance(sender)).isEqualTo(10);
        assertThat(balance(recipient)).isZero();
    }

    @Test
    void rejectsMissingAmountsAndMalformedRequests() throws Exception {
        long from = createAccount();
        long to = createAccount();
        mvc.perform(post("/accounts/{id}/deposits", from).contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());
        mvc.perform(post("/transfers").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromAccountId\":%d,\"toAccountId\":%d}".formatted(from, to)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());
        mvc.perform(post("/transfers").contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());
        mvc.perform(get("/accounts/abc/balance"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());
    }

    @Test
    void rejectsAmbiguousDepositsWithoutChangingTheBalance() throws Exception {
        long account = createAccount();

        mvc.perform(post("/accounts/{id}/deposits", account).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amountPaise\":1,\"amountPaise\":10}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());
        mvc.perform(post("/accounts/{id}/deposits", account).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amountPaise\":10} garbage"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());

        assertThat(balance(account)).isZero();
    }

    @Test
    void rejectsAmbiguousTransfersWithoutChangingAnyBalance() throws Exception {
        long sender = createAccount();
        long recipient = createAccount();
        long otherRecipient = createAccount();
        mvc.perform(deposit(sender, "10")).andExpect(status().isNoContent());
        String transferFields = "\"fromAccountId\":%s,\"toAccountId\":%s,\"amountPaise\":5".formatted(sender, recipient);

        mvc.perform(post("/transfers").contentType(MediaType.APPLICATION_JSON)
                        .content("{%s,\"toAccountId\":%s}".formatted(transferFields, otherRecipient)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());
        mvc.perform(post("/transfers").contentType(MediaType.APPLICATION_JSON)
                        .content("{%s} {}".formatted(transferFields)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());

        assertThat(balance(sender)).isEqualTo(10);
        assertThat(balance(recipient)).isZero();
        assertThat(balance(otherRecipient)).isZero();
    }

    @Test
    void rejectsUnsupportedAccountResponseTypeBeforeCreatingAnAccount() throws Exception {
        String countAccounts = "SELECT COUNT(*) FROM accounts";
        long before = jdbc.sql(countAccounts).query(Long.class).single();

        mvc.perform(post("/accounts").accept(MediaType.TEXT_PLAIN)).andExpect(status().isNotAcceptable())
                .andExpect(jsonPath("$.error").value("Not Acceptable"));

        assertThat(jdbc.sql(countAccounts).query(Long.class).single()).isEqualTo(before);
    }

    @Test
    void rejectsTransferToSameAccount() throws Exception {
        long account = createAccount();
        mvc.perform(deposit(account, "10")).andExpect(status().isNoContent());

        mvc.perform(transfer(account, account, "1")).andExpect(status().isBadRequest());

        assertThat(balance(account)).isEqualTo(10);
    }

    @Test
    void returnsNotFoundForMissingAccounts() throws Exception {
        long account = createAccount();
        long missing = Long.MAX_VALUE;
        mvc.perform(deposit(account, "10")).andExpect(status().isNoContent());

        mvc.perform(get("/accounts/{id}/balance", missing)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("Account " + missing + " not found"));
        mvc.perform(deposit(missing, "1")).andExpect(status().isNotFound());
        mvc.perform(transfer(missing, account, "1")).andExpect(status().isNotFound());
        mvc.perform(transfer(account, missing, "1")).andExpect(status().isNotFound());

        assertThat(balance(account)).isEqualTo(10);
    }

    @Test
    void rejectsOverflowAndLeavesBothBalancesIntact() throws Exception {
        long sender = createAccount();
        long recipient = createAccount();
        mvc.perform(deposit(sender, "10")).andExpect(status().isNoContent());
        mvc.perform(deposit(recipient, Long.toString(Long.MAX_VALUE))).andExpect(status().isNoContent());

        mvc.perform(deposit(recipient, "1")).andExpect(status().isConflict());
        assertThat(balance(recipient)).isEqualTo(Long.MAX_VALUE);

        mvc.perform(transfer(sender, recipient, "1")).andExpect(status().isConflict());
        assertThat(balance(sender)).isEqualTo(10);
        assertThat(balance(recipient)).isEqualTo(Long.MAX_VALUE);
    }

    @Test
    void competingTransfersCannotOverdrawAndConserveTheTotal() throws Exception {
        long sender = createAccount();
        long firstRecipient = createAccount();
        long secondRecipient = createAccount();
        mvc.perform(deposit(sender, "100")).andExpect(status().isNoContent());

        CyclicBarrier requestsReady = new CyclicBarrier(2);
        RequestPostProcessor dispatchTogether = request -> {
            assertDoesNotThrow(() -> requestsReady.await(5, SECONDS));
            return request;
        };

        int firstStatus;
        int secondStatus;
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> mvc.perform(transfer(sender, firstRecipient, "75")
                    .with(dispatchTogether)).andReturn().getResponse().getStatus());
            var second = workers.submit(() -> mvc.perform(transfer(sender, secondRecipient, "75")
                    .with(dispatchTogether)).andReturn().getResponse().getStatus());
            firstStatus = first.get(10, SECONDS);
            secondStatus = second.get(10, SECONDS);
        } finally {
            workers.shutdownNow();
        }

        assertThat(new int[]{firstStatus, secondStatus}).containsExactlyInAnyOrder(204, 409);
        long remaining = balance(sender);
        long firstCredit = balance(firstRecipient);
        long secondCredit = balance(secondRecipient);
        assertThat(remaining).isEqualTo(25);
        assertThat(firstCredit).isEqualTo(firstStatus == 204 ? 75 : 0);
        assertThat(secondCredit).isEqualTo(secondStatus == 204 ? 75 : 0);
        assertThat(remaining + firstCredit + secondCredit).isEqualTo(100);
    }

    private long createAccount() throws Exception {
        var response = mvc.perform(post("/accounts")).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        var account = JsonPath.parse(response);
        assertThat(account.<Number>read("$.balancePaise").longValue()).isZero();
        return account.<Number>read("$.accountId").longValue();
    }

    private long balance(long accountId) throws Exception {
        var response = mvc.perform(get("/accounts/{id}/balance", accountId)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        var account = JsonPath.parse(response);
        assertThat(account.<Number>read("$.accountId").longValue()).isEqualTo(accountId);
        return account.<Number>read("$.balancePaise").longValue();
    }

    private MockHttpServletRequestBuilder deposit(long accountId, String amount) {
        return post("/accounts/{id}/deposits", accountId).contentType(MediaType.APPLICATION_JSON)
                .content("{\"amountPaise\":%s}".formatted(amount));
    }

    private MockHttpServletRequestBuilder transfer(long from, long to, String amount) {
        return post("/transfers").contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromAccountId\":%s,\"toAccountId\":%s,\"amountPaise\":%s}".formatted(from, to, amount));
    }
}
