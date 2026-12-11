package com.example.backend.ai;

import com.example.backend.finance.FinanceHelpers;

/** Hàm chuyển kiểu có giá trị mặc định dùng riêng trong module AI. */
final class AiHelpers {
    private AiHelpers() { }

    static long asLong(Object val, long def) {
        if (val == null) return def;
        if (val instanceof Number n) return Math.round(n.doubleValue());
        try {
            return Math.round(Double.parseDouble(String.valueOf(val).trim()));
        } catch (NumberFormatException ex) {
            return def;
        }
    }

    static Long nullableLong(Object val) {
        if (val == null) return null;
        if (val instanceof Number n) {
            long v = n.longValue();
            return v > 0 ? v : null;
        }
        try {
            long v = Long.parseLong(String.valueOf(val).trim());
            return v > 0 ? v : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static int asInt(Object val, int def) {
        return (int) asLong(val, def);
    }

    static double asDouble(Object val, double def) {
        if (val == null) return def;
        if (val instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(String.valueOf(val).trim());
        } catch (NumberFormatException ex) {
            return def;
        }
    }

    static String str(Object val, String def) {
        if (val == null) return def;
        String s = String.valueOf(val);
        return s.isBlank() ? def : s;
    }

    static boolean asBool(Object val) {
        return FinanceHelpers.asBool(val);
    }

    static String nullableStr(Object val) {
        return FinanceHelpers.nullableStr(val);
    }
}
