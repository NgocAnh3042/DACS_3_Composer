package com.example.backend.finance;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.WeekFields;
import java.util.HexFormat;
import java.util.Locale;

/** Các hàm tiện ích dùng chung cho module tài chính, đối soát, hoàn tiền và OTP giao hàng. */
public final class FinanceHelpers {
    public static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    public static final DateTimeFormatter SQL_DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    public static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
    public static final DateTimeFormatter DATE_ONLY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private FinanceHelpers() { }

    public static LocalDateTime nowVn() {
        return LocalDateTime.now(VN_ZONE);
    }

    public static String fmtDt(LocalDateTime ldt) {
        return ldt == null ? null : ldt.format(SQL_DT);
    }

    public static String fmtObjDt(Object obj) {
        if (obj == null) return null;
        if (obj instanceof Timestamp ts) return ts.toLocalDateTime().format(SQL_DT);
        if (obj instanceof LocalDateTime ldt) return ldt.format(SQL_DT);
        String s = String.valueOf(obj);
        if (s.length() >= 19) {
            return s.substring(0, 19).replace('T', ' ');
        }
        return s;
    }

    public static LocalDate objToLocalDate(Object obj) {
        if (obj == null) return null;
        if (obj instanceof Timestamp ts) return ts.toLocalDateTime().toLocalDate();
        if (obj instanceof java.sql.Date d) return d.toLocalDate();
        if (obj instanceof LocalDateTime ldt) return ldt.toLocalDate();
        String s = String.valueOf(obj).trim();
        if (s.length() >= 10) {
            try {
                return LocalDate.parse(s.substring(0, 10));
            } catch (DateTimeParseException ignored) { }
        }
        return null;
    }

    public static Timestamp parseTimestamp(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String clean = raw.trim().replace('T', ' ');
        if (clean.length() == 10) clean += " 00:00:00";
        else if (clean.length() == 16) clean += ":00";
        else if (clean.length() > 19) clean = clean.substring(0, 19);
        try {
            return Timestamp.valueOf(clean);
        } catch (IllegalArgumentException ex) {
            try {
                return Timestamp.valueOf(LocalDateTime.parse(raw.trim()));
            } catch (DateTimeParseException ignored) {
                return null;
            }
        }
    }

    public static String isoWeekPeriodCode(LocalDate date) {
        WeekFields wf = WeekFields.ISO;
        int weekBasedYear = date.get(wf.weekBasedYear());
        int weekOfYear = date.get(wf.weekOfWeekBasedYear());
        return String.format(Locale.ROOT, "%d-W%02d", weekBasedYear, weekOfYear);
    }

    public static int roundBps(long amountVnd, int bps, String mode) {
        long res = roundBpsLong(amountVnd, bps, mode);
        return (int) res;
    }

    public static long roundBpsLong(long amountVnd, int bps, String mode) {
        if (amountVnd == 0 || bps == 0) return 0L;
        long sign = amountVnd < 0 ? -1L : 1L;
        long absAmt = Math.abs(amountVnd);
        long product = absAmt * Math.max(0, bps);
        String upper = mode == null ? "HALF_UP_VND" : mode.toUpperCase(Locale.ROOT);
        long result = switch (upper) {
            case "FLOOR_VND" -> product / 10000L;
            case "CEIL_VND" -> (product + 9999L) / 10000L;
            default -> (product + 5000L) / 10000L;
        };
        return sign * result;
    }

    public static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public static long asLong(Object val) {
        if (val == null) return 0L;
        if (val instanceof Number n) return Math.round(n.doubleValue());
        try {
            return Math.round(Double.parseDouble(String.valueOf(val)));
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    public static int asInt(Object val) {
        return (int) asLong(val);
    }

    public static double asDouble(Object val) {
        if (val == null) return 0.0;
        if (val instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(String.valueOf(val));
        } catch (NumberFormatException ex) {
            return 0.0;
        }
    }

    public static boolean asBool(Object val) {
        if (val == null) return false;
        if (val instanceof Boolean b) return b;
        if (val instanceof Number n) return n.intValue() != 0;
        return Boolean.parseBoolean(String.valueOf(val));
    }

    public static String str(Object val) {
        return val == null ? "" : String.valueOf(val);
    }

    public static String nullableStr(Object val) {
        return val == null ? null : String.valueOf(val);
    }

    public static String upper(Object val) {
        return val == null ? null : String.valueOf(val).toUpperCase(Locale.ROOT);
    }

    public static String formatVnd(long amount) {
        return String.format(Locale.GERMAN, "%,d", amount).replace(',', '.') + "đ";
    }

    public static String csvCell(Object val) {
        String s = val == null ? "" : String.valueOf(val);
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }
}
