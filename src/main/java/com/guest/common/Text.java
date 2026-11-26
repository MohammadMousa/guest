package com.guest.common;

public final class Text {
    private Text() {}

    public static String trim(String value) {
        return value == null ? null : value.strip();
    }

    /** Trimmed, with an empty value treated as not given. */
    public static String optional(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /** Digits only, with Arabic-Indic and other digit forms turned into 0-9. */
    public static String digits(String value) {
        var out = new StringBuilder();
        value.codePoints().forEach(c -> {
            int digit = Character.digit(c, 10);
            if (digit >= 0) out.append(digit);
        });
        return out.toString();
    }

    /** Makes %, _ and \ ordinary characters inside a LIKE pattern. */
    public static String likeContains(String value) {
        return "%" + value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }
}
