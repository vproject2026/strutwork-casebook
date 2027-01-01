package dev.strutwork.obfuscation;

/** Masking styles. Short values are hidden completely because a partial mask would reveal most of them. */
final class Masks {

    static final String FULL = "****";

    private Masks() {
    }

    static String last4(String value) {
        return value.length() < 8 ? FULL : FULL + value.substring(value.length() - 4);
    }

    static String email(String value) {
        int at = value.indexOf('@');
        return at < 1 ? FULL : value.charAt(0) + FULL + value.substring(at);
    }

    /** Luhn checksum, so that order numbers and timestamps are left readable. */
    static boolean isCardNumber(String text) {
        int sum = 0;
        boolean twice = false;
        for (int i = text.length() - 1; i >= 0; i--) {
            int digit = text.charAt(i) - '0';
            if (digit < 0 || digit > 9) {
                continue;
            }
            if (twice) {
                digit = digit > 4 ? digit * 2 - 9 : digit * 2;
            }
            sum += digit;
            twice = !twice;
        }
        return sum % 10 == 0;
    }
}
