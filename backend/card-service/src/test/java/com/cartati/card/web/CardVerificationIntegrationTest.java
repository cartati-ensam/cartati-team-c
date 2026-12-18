package com.cartati.card.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** The live card check POST /internal/v1/cards/verify (CFL-73, contracts/issuer-card.yaml). */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "cartati.consumers.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class CardVerificationIntegrationTest {

    private static final String VERIFY = "/internal/v1/cards/verify";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    private String cardId;
    private String accountId;
    private String pan;
    private String cvv;
    private String expiry;      // MM/YY
    private String maskedPan;

    /** Every test starts with a fresh ACTIVE card, issued through the real API. */
    @BeforeEach
    void issueACard() throws Exception {
        String holder = mvc.perform(post("/api/cardholders").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("userId", UUID.randomUUID(),
                                "firstName", "Amina", "lastName", "Alaoui", "phoneNumber", "0612345678"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        accountId = UUID.randomUUID().toString();
        String issued = mvc.perform(post("/api/cards").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "holderId", json.readTree(holder).get("id").asText(), "accountId", accountId))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        JsonNode body = json.readTree(issued);
        pan = body.get("pan").asText();
        cvv = body.get("cvv").asText();
        cardId = body.get("card").get("id").asText();
        maskedPan = body.get("card").get("maskedPan").asText();
        expiry = mmYy(YearMonth.of(body.get("card").get("expiryYear").asInt(),
                body.get("card").get("expiryMonth").asInt()));
    }

    @Test
    void a_valid_card_is_ok_with_ids_and_no_secret() throws Exception {
        UUID transactionId = UUID.randomUUID();
        String body = verify(request(transactionId, pan, expiry, cvv))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transactionId").value(transactionId.toString()))
                .andExpect(jsonPath("$.result").value("OK"))
                .andExpect(jsonPath("$.cardId").value(cardId))
                .andExpect(jsonPath("$.accountId").value(accountId))
                .andExpect(jsonPath("$.productType").value("CLASSIC"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.maskedPan").value(maskedPan))
                .andExpect(jsonPath("$.checkedAt").exists())
                .andReturn().getResponse().getContentAsString();
        // the response never carries the PAN, the CVV or the expiry
        assertThat(body).doesNotContain(pan).doesNotContain("cvv").doesNotContain("expiry");
    }

    @Test
    void an_unknown_card_gives_unknown_card_and_no_ids() throws Exception {
        verify(request(UUID.randomUUID(), "4970100000000000", expiry, cvv))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("UNKNOWN_CARD"))
                .andExpect(jsonPath("$.checkedAt").exists())
                .andExpect(jsonPath("$.cardId").doesNotExist())
                .andExpect(jsonPath("$.accountId").doesNotExist())
                .andExpect(jsonPath("$.maskedPan").doesNotExist());
    }

    @Test
    void a_blocked_card_is_reported() throws Exception {
        setStatus("BLOCKED");
        verify(request(UUID.randomUUID(), pan, expiry, cvv))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("BLOCKED"))
                .andExpect(jsonPath("$.status").value("BLOCKED"))
                .andExpect(jsonPath("$.cardId").value(cardId));
    }

    @Test
    void an_opposed_card_is_reported() throws Exception {
        setStatus("OPPOSED");
        verify(request(UUID.randomUUID(), pan, expiry, cvv))
                .andExpect(jsonPath("$.result").value("OPPOSED"));
    }

    @Test
    void a_closed_card_is_reported() throws Exception {
        setStatus("CLOSED");
        verify(request(UUID.randomUUID(), pan, expiry, cvv))
                .andExpect(jsonPath("$.result").value("CLOSED"));
    }

    @Test
    void the_status_is_checked_before_the_cvv() throws Exception {
        setStatus("BLOCKED");
        verify(request(UUID.randomUUID(), pan, expiry, wrong(cvv)))
                .andExpect(jsonPath("$.result").value("BLOCKED"));
    }

    @Test
    void an_expired_card_is_reported() throws Exception {
        YearMonth lastMonth = YearMonth.now(ZoneOffset.UTC).minusMonths(1);
        setExpiry(lastMonth);
        verify(request(UUID.randomUUID(), pan, mmYy(lastMonth), cvv))
                .andExpect(jsonPath("$.result").value("EXPIRED"));
    }

    @Test
    void a_card_is_still_valid_during_its_expiry_month() throws Exception {
        YearMonth thisMonth = YearMonth.now(ZoneOffset.UTC);
        setExpiry(thisMonth);
        verify(request(UUID.randomUUID(), pan, mmYy(thisMonth), cvv))
                .andExpect(jsonPath("$.result").value("OK"));
    }

    @Test
    void a_wrong_expiry_gives_expiry_mismatch() throws Exception {
        YearMonth oneYearLater = YearMonth.now(ZoneOffset.UTC).plusYears(4);
        verify(request(UUID.randomUUID(), pan, mmYy(oneYearLater), cvv))
                .andExpect(jsonPath("$.result").value("EXPIRY_MISMATCH"));
    }

    @Test
    void a_wrong_cvv_gives_cvv_mismatch() throws Exception {
        verify(request(UUID.randomUUID(), pan, expiry, wrong(cvv)))
                .andExpect(jsonPath("$.result").value("CVV_MISMATCH"))
                .andExpect(jsonPath("$.cardId").value(cardId));
    }

    @Test
    void no_cvv_means_the_cvv_is_not_checked() throws Exception {
        Map<String, Object> walletPayment = request(UUID.randomUUID(), pan, expiry, null);
        walletPayment.put("channel", "WALLET_QR");
        verify(walletPayment).andExpect(jsonPath("$.result").value("OK"));
    }

    @Test
    void the_check_is_read_only_and_can_be_repeated() throws Exception {
        UUID transactionId = UUID.randomUUID();
        String before = jdbc.queryForMap("SELECT status, version FROM cards WHERE id = ?::uuid", cardId).toString();
        verify(request(transactionId, pan, expiry, cvv)).andExpect(jsonPath("$.result").value("OK"));
        verify(request(transactionId, pan, expiry, cvv)).andExpect(jsonPath("$.result").value("OK"));
        assertThat(jdbc.queryForMap("SELECT status, version FROM cards WHERE id = ?::uuid", cardId).toString())
                .isEqualTo(before);
    }

    @Test
    void a_malformed_request_gives_400_without_echoing_the_card() throws Exception {
        String body = verify(request(UUID.randomUUID(), "4970101234", "13/30", "12"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors.pan").exists())
                .andExpect(jsonPath("$.errors.expiry").exists())
                .andExpect(jsonPath("$.errors.cvv").exists())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("4970101234").doesNotContain("13/30");
    }

    @Test
    void a_missing_amount_gives_400() throws Exception {
        Map<String, Object> noAmount = request(UUID.randomUUID(), pan, expiry, cvv);
        noAmount.remove("amountMinor");
        verify(noAmount).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.amountMinor").exists());
    }

    @Test
    void neither_the_pan_nor_the_cvv_reach_the_logs(CapturedOutput output) throws Exception {
        UUID transactionId = UUID.randomUUID();
        verify(request(transactionId, pan, expiry, wrong(cvv))).andExpect(status().isOk());
        verify(request(UUID.randomUUID(), pan, "13/99", "1")).andExpect(status().isBadRequest());
        assertThat(output.getAll())
                .doesNotContain(pan)
                .contains("txn=" + transactionId)     // every line of the check is traced by transactionId
                .contains(maskedPan);
    }

    @Test
    void the_check_answers_well_under_500_ms() throws Exception {
        verify(request(UUID.randomUUID(), pan, expiry, cvv));   // warm-up: the first call loads classes
        int calls = 20;
        long start = System.nanoTime();
        for (int i = 0; i < calls; i++) {
            verify(request(UUID.randomUUID(), pan, expiry, cvv)).andExpect(status().isOk());
        }
        long averageMs = (System.nanoTime() - start) / calls / 1_000_000;
        assertThat(averageMs).isLessThan(100);   // contract budget: 500 ms
    }

    private ResultActions verify(Map<String, Object> body) throws Exception {
        return mvc.perform(post(VERIFY).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)));
    }

    private static Map<String, Object> request(UUID transactionId, String pan, String expiry, String cvv) {
        Map<String, Object> body = new HashMap<>();
        body.put("transactionId", transactionId);
        body.put("pan", pan);
        body.put("expiry", expiry);
        if (cvv != null) {
            body.put("cvv", cvv);
        }
        body.put("channel", "ECOMMERCE");
        body.put("amountMinor", 12_550);
        body.put("merchantId", "M-0001");
        return body;
    }

    private void setStatus(String newStatus) {
        jdbc.update("UPDATE cards SET status = ? WHERE id = ?::uuid", newStatus, cardId);
    }

    private void setExpiry(YearMonth expiryMonth) {
        jdbc.update("UPDATE cards SET expiry_month = ?, expiry_year = ? WHERE id = ?::uuid",
                expiryMonth.getMonthValue(), expiryMonth.getYear(), cardId);
    }

    private static String mmYy(YearMonth month) {
        return String.format("%02d/%02d", month.getMonthValue(), month.getYear() % 100);
    }

    private static String wrong(String cvv) {
        return String.format("%03d", (Integer.parseInt(cvv) + 1) % 1000);
    }
}
