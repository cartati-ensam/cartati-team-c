package com.cartati.card.exception;

/** Amounts in the error messages the user reads. Integer arithmetic only, never a double. */
final class Amounts {

    private Amounts() {
    }

    /** 5000000 cents -> "50 000,00 MAD". Limits are never negative. */
    static String mad(long amountMinor) {
        String units = Long.toString(amountMinor / 100).replaceAll("\\B(?=(\\d{3})+$)", " ");
        return "%s,%02d MAD".formatted(units, amountMinor % 100);
    }
}
