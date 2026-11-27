package com.tms.compliance.adapter.angola;

import com.tms.compliance.spi.ComplianceException;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Money written for AGT with at most two decimal places. */
final class AgtMoney {

    private AgtMoney() {
    }

    static String atMostTwoDecimals(BigDecimal amount, String field) {
        try {
            return amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString();
        } catch (ArithmeticException ex) {
            throw new ComplianceException(
                    "TAX_SCALE",
                    field + " has more than 2 decimal places: " + amount.toPlainString());
        }
    }
}
