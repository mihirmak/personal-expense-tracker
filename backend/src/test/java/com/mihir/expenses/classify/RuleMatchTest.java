package com.mihir.expenses.classify;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

/** The rule-matching keys added in V6: amount_min / amount_max (rupees, inclusive) and contains_any. */
class RuleMatchTest {
    private final RuleEngine engine = new RuleEngine(null, new ObjectMapper());

    private static RuleEngine.Facts upi(String direction, String raw, String counterparty, long paise) {
        return new RuleEngine.Facts("UPI", direction, raw, counterparty, paise);
    }

    @Test void amountMinSplitsFamilyTransfersFromEverydayPayments() {
        String rule = "{\"counterparty_prefix\":\"RAHUL K\",\"direction\":\"debit\",\"amount_min\":1000}";
        assertThat(engine.matches(rule, upi("debit", "UPI-RAHUL KUMAR SHAH-X", "RAHUL KUMAR SHAH", 100_000))).isTrue();  // Rs 1,000
        assertThat(engine.matches(rule, upi("debit", "UPI-RAHUL KUMAR SHAH-X", "RAHUL KUMAR SHAH", 99_999))).isFalse();
        assertThat(engine.matches(rule, upi("debit", "WDL TFR UPI/DR/1/Rahul Ku/SBIN", "Rahul Ku", 5_000_000))).isTrue();     // SBI spelling
    }

    @Test void amountMaxIsInclusive() {
        String rule = "{\"channel\":\"UPI\",\"direction\":\"credit\",\"amount_max\":4000}";
        assertThat(engine.matches(rule, upi("credit", "x", "FRIEND", 400_000))).isTrue();
        assertThat(engine.matches(rule, upi("credit", "x", "FRIEND", 400_001))).isFalse();
        assertThat(engine.matches(rule, upi("debit", "x", "FRIEND", 100))).isFalse();
    }

    @Test void containsAnyNeedsOneOfThePhrases() {
        String rule = "{\"contains_any\":[\"AUCC.\",\"AUCCPAY@\"],\"direction\":\"debit\"}";
        assertThat(engine.matches(rule, upi("debit", "UPI-CBCC-AUCCPAY@AUBIZ-AUBL0MER000-1-UPI", "CBCC", 1))).isTrue();
        assertThat(engine.matches(rule, upi("debit", "WDL TFR UPI/DR/1/ASHA KU/AUBL/aucc.99309/Tran", "ASHA KU", 1))).isTrue();
        assertThat(engine.matches(rule, upi("debit", "UPI-ZOMATO-PAYZOMATO@HDFCBANK", "ZOMATO", 1))).isFalse();
    }

    @Test void interestRuleMatchesBothBanks() {
        String rule = "{\"contains_any\":[\"INTEREST PAID TILL\",\"INTEREST CREDIT\"],\"direction\":\"credit\"}";
        assertThat(engine.matches(rule, new RuleEngine.Facts("OTHER", "credit", "INTEREST PAID TILL 30-SEP-2026", null, 106_300))).isTrue();
        assertThat(engine.matches(rule, new RuleEngine.Facts("OTHER", "credit", "INTEREST CREDIT", null, 199_700))).isTrue();
    }

    @Test void malformedRulesMatchNothingAndDoNotThrow() {
        RuleEngine.Facts f = upi("debit", "UPI-SOMEONE", "SOMEONE", 100);
        assertThat(engine.matches("{not json", f)).isFalse();
        assertThat(engine.matches("[1,2,3]", f)).isFalse();      // valid JSON, but not a rule
        assertThat(engine.matches("", f)).isFalse();
        assertThat(engine.matches(null, f)).isFalse();
    }

    @Test void parsedRulesAreReusedAcrossRows() {
        String rule = "{\"direction\":\"debit\",\"counterparty\":\"SWIGGY\"}";
        for (int i = 0; i < 3; i++) {
            assertThat(engine.matches(rule, upi("debit", "UPI-SWIGGY", "SWIGGY", 100))).isTrue();
            assertThat(engine.matches(rule, upi("credit", "UPI-SWIGGY", "SWIGGY", 100))).isFalse();
        }
    }
}
