package com.cartati.issuer.authorization.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.domain.RefusalCode;
import com.cartati.issuer.authorization.dto.AuthorizationRequest;
import com.cartati.issuer.authorization.dto.AuthorizationRequest.Channel;
import com.cartati.issuer.authorization.dto.AuthorizationResponse;
import com.cartati.issuer.authorization.dto.CardCheckResult;
import com.cartati.issuer.authorization.dto.CardVerificationResponse;
import com.cartati.issuer.authorization.dto.TopUpRequest;
import com.cartati.issuer.authorization.support.FakeCardService;
import com.cartati.issuer.authorization.support.FakeOtpCodeGenerator;
import com.cartati.issuer.authorization.support.TestBeans;

/**
 * CFL-122: a payment with a prepaid card, never above the money on the card. On a real PostgreSQL.
 * The card holds 500,00 MAD and its limits are far higher, so only the balance can refuse.
 * Payments at the same time: AccountConcurrencyTest. The rule of the database: IssuerSchemaMigrationTest.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@Testcontainers
@Import(TestBeans.class)
class PrepaidPaymentTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired AuthorizationService payments;
    @Autowired ReversalService reversals;
    @Autowired TopUpService topUps;
    @Autowired FakeCardService cardService;
    @Autowired JdbcTemplate jdbc;

    private final UUID owner = UUID.randomUUID();
    private final UUID card = UUID.randomUUID();
    private UUID prepaid;

    @BeforeEach
    void aPrepaidCardWith500() {
        prepaid = insertAccount("PREPAID", 50_000L);
        jdbc.update("""
                INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents,
                                            max_balance_cents, sequence)
                VALUES (?, ?, 1000000, 1000000, 200000, 0)
                """, card, prepaid);
        cardService.behaviour = call -> new CardVerificationResponse(call.transactionId(), CardCheckResult.OK, card,
                prepaid, "PREPAID", "ACTIVE", "497011******1234", Instant.now());
    }

    @Test
    void one_cent_more_than_the_card_holds_is_refused_and_moves_nothing() {
        assertRefused(payments.authorize(payment(50_001L, Channel.TERMINAL)));

        assertMoney(50_000L, 0L);
    }

    @Test
    void the_whole_card_can_be_spent_then_nothing_more() {
        assertApproved(payments.authorize(payment(50_000L, Channel.TERMINAL)));
        assertMoney(50_000L, 50_000L);   // reserved: the balance moves at the capture

        assertRefused(payments.authorize(payment(1L, Channel.TERMINAL)));
        assertMoney(50_000L, 50_000L);
    }

    @Test
    void the_money_already_reserved_cannot_be_spent_again() {
        assertApproved(payments.authorize(payment(30_000L, Channel.TERMINAL)));

        assertRefused(payments.authorize(payment(20_001L, Channel.TERMINAL)));
        assertApproved(payments.authorize(payment(20_000L, Channel.TERMINAL)));
        assertMoney(50_000L, 50_000L);
    }

    @Test
    void an_online_payment_is_refused_after_the_right_code_if_the_money_is_gone() {
        AuthorizationRequest online = payment(40_000L, Channel.ECOMMERCE);
        assertThat(payments.authorize(online).status()).isEqualTo(AuthorizationStatus.OTP_REQUIRED);
        assertApproved(payments.authorize(payment(20_000L, Channel.TERMINAL)));   // while the code is typed

        assertRefused(payments.authorize(withCode(online)));
        assertMoney(50_000L, 20_000L);
    }

    @Test
    void a_refused_payment_passes_after_a_top_up_with_a_new_transaction() {
        AuthorizationRequest refused = payment(70_000L, Channel.TERMINAL);
        assertRefused(payments.authorize(refused));

        UUID current = insertAccount("CHECKING", 100_000L);
        topUps.topUp(owner, card, UUID.randomUUID(), new TopUpRequest(current, 20_000L, "MAD"));

        assertRefused(payments.authorize(refused));   // the same transactionId keeps its answer
        assertApproved(payments.authorize(payment(70_000L, Channel.TERMINAL)));
        assertMoney(70_000L, 70_000L);
    }

    @Test
    void a_cancelled_payment_makes_the_money_of_the_card_usable_again() {
        AuthorizationRequest first = payment(50_000L, Channel.TERMINAL);
        assertApproved(payments.authorize(first));

        reversals.reverse(first.transactionId());

        assertApproved(payments.authorize(payment(50_000L, Channel.TERMINAL)));
        assertMoney(50_000L, 50_000L);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private static void assertApproved(AuthorizationResponse answer) {
        assertThat(answer.status()).isEqualTo(AuthorizationStatus.AUTORISEE);
    }

    private static void assertRefused(AuthorizationResponse answer) {
        assertThat(answer.status()).isEqualTo(AuthorizationStatus.REFUSEE);
        assertThat(answer.refusalCode()).isEqualTo(RefusalCode.SOLDE_INSUFFISANT);
        assertThat(answer.authorizationCode()).isNull();
    }

    private void assertMoney(long balanceCents, long holdCents) {
        assertThat(jdbc.queryForMap("SELECT balance_cents, hold_cents FROM accounts WHERE id = ?", prepaid))
                .containsEntry("balance_cents", balanceCents)
                .containsEntry("hold_cents", holdCents);
    }

    private static AuthorizationRequest payment(long amountMinor, Channel channel) {
        return new AuthorizationRequest(UUID.randomUUID(), amountMinor, "MAD", "4970111234561234", "12/27", "123",
                null, channel, "M-001", "MA", Instant.now());
    }

    private static AuthorizationRequest withCode(AuthorizationRequest request) {
        return new AuthorizationRequest(request.transactionId(), request.amountMinor(), request.currency(),
                request.pan(), request.expiry(), request.cvv(), FakeOtpCodeGenerator.CODE, request.channel(),
                request.merchantId(), request.merchantCountry(), Instant.now());
    }

    private UUID insertAccount(String type, long balanceCents) {
        return jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id)
                VALUES (?, ?, ?, gen_random_uuid()) RETURNING id
                """, UUID.class, type, balanceCents, owner);
    }
}
