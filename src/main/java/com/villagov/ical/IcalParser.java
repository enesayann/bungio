package com.villagov.ical;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure JDK RFC 5545 iCalendar parser and privacy-safe exporter (never exports guest PII).
 */
public final class IcalParser {

    private static final DateTimeFormatter BASIC_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter UTC_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    private IcalParser() {}

    public record ParsedEvent(String uid, LocalDate startDate, LocalDate endDate, String summary) {}

    public record ExportEvent(String uid, LocalDate startDate, LocalDate endDate, String summary) {}

    public static List<ParsedEvent> parseEvents(String icsBody) {
        if (icsBody == null || icsBody.isBlank()) {
            throw new IllegalArgumentException("Invalid iCalendar payload: empty body.");
        }
        List<String> lines = unfoldLines(icsBody);
        int beginIdx = -1;
        int endIdx = -1;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (beginIdx < 0 && "BEGIN:VCALENDAR".equalsIgnoreCase(line)) {
                beginIdx = i;
            } else if (beginIdx >= 0 && "END:VCALENDAR".equalsIgnoreCase(line)) {
                endIdx = i;
                break;
            }
        }
        if (beginIdx < 0 || endIdx <= beginIdx) {
            throw new IllegalArgumentException(
                    "Invalid iCalendar payload: missing BEGIN:VCALENDAR / END:VCALENDAR envelope.");
        }
        List<ParsedEvent> events = new ArrayList<>();

        boolean inEvent = false;
        String uid = null;
        LocalDate start = null;
        LocalDate end = null;
        String summary = null;
        boolean cancelled = false;

        for (int i = beginIdx + 1; i < endIdx; i++) {
            String line = lines.get(i);
            if ("BEGIN:VEVENT".equalsIgnoreCase(line)) {
                inEvent = true;
                uid = null;
                start = null;
                end = null;
                summary = null;
                cancelled = false;
                continue;
            }
            if ("END:VEVENT".equalsIgnoreCase(line)) {
                if (inEvent && !cancelled && start != null) {
                    LocalDate effectiveEnd = (end != null && end.isAfter(start)) ? end : start.plusDays(1);
                    String effectiveUid = (uid != null && !uid.isBlank())
                            ? uid.trim()
                            : (start + "_" + effectiveEnd);
                    String effectiveSummary = (summary != null && !summary.isBlank())
                            ? unescapeText(summary.trim())
                            : "Dis Takvim";
                    if (effectiveSummary.length() > 140) {
                        effectiveSummary = effectiveSummary.substring(0, 140);
                    }
                    events.add(new ParsedEvent(effectiveUid, start, effectiveEnd, effectiveSummary));
                }
                inEvent = false;
                continue;
            }
            if (!inEvent) {
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String keyPart = line.substring(0, colon);
            String value = line.substring(colon + 1).trim();
            int semi = keyPart.indexOf(';');
            String propName = (semi >= 0 ? keyPart.substring(0, semi) : keyPart).toUpperCase(Locale.ROOT);

            switch (propName) {
                case "UID" -> uid = value;
                case "DTSTART" -> start = parseDateValue(value);
                case "DTEND" -> end = parseDateValue(value);
                case "SUMMARY" -> summary = value;
                case "STATUS" -> cancelled = "CANCELLED".equalsIgnoreCase(value);
                default -> {
                    // Ignore non-availability metadata
                }
            }
        }
        return events;
    }

    public static String exportCalendar(String propertyName, List<ExportEvent> events, Instant now) {
        String stamp = UTC_STAMP.format(now);
        StringBuilder sb = new StringBuilder();
        sb.append("BEGIN:VCALENDAR\r\n");
        sb.append("VERSION:2.0\r\n");
        sb.append("PRODID:-//Villagov//Calendar Export//TR\r\n");
        sb.append("CALSCALE:GREGORIAN\r\n");
        sb.append("METHOD:PUBLISH\r\n");
        sb.append("X-WR-CALNAME:").append(escapeText(propertyName)).append("\r\n");
        for (ExportEvent e : events) {
            if (e.startDate() == null || e.endDate() == null || !e.endDate().isAfter(e.startDate())) {
                continue;
            }
            sb.append("BEGIN:VEVENT\r\n");
            sb.append("UID:").append(escapeText(e.uid())).append("@villagov.local\r\n");
            sb.append("DTSTAMP:").append(stamp).append("\r\n");
            sb.append("DTSTART;VALUE=DATE:").append(BASIC_DATE.format(e.startDate())).append("\r\n");
            sb.append("DTEND;VALUE=DATE:").append(BASIC_DATE.format(e.endDate())).append("\r\n");
            sb.append("SUMMARY:").append(escapeText(e.summary())).append("\r\n");
            sb.append("END:VEVENT\r\n");
        }
        sb.append("END:VCALENDAR\r\n");
        return sb.toString();
    }

    private static List<String> unfoldLines(String raw) {
        String normalized = raw.replace("\r\n", "\n").replace('\r', '\n');
        String[] split = normalized.split("\n");
        List<String> out = new ArrayList<>(split.length);
        for (String line : split) {
            if ((line.startsWith(" ") || line.startsWith("\t")) && !out.isEmpty()) {
                out.set(out.size() - 1, out.get(out.size() - 1) + line.substring(1));
            } else if (!line.isEmpty()) {
                out.add(line);
            }
        }
        return out;
    }

    private static LocalDate parseDateValue(String raw) {
        String clean = raw.trim();
        if (clean.length() < 8) {
            return null;
        }
        String ymd = clean.substring(0, 8);
        try {
            return LocalDate.parse(ymd, BASIC_DATE);
        } catch (Exception ex) {
            return null;
        }
    }

    private static String escapeText(String val) {
        if (val == null) {
            return "";
        }
        return val.replace("\\", "\\\\")
                .replace("\r", "")
                .replace("\n", "\\n")
                .replace(",", "\\,")
                .replace(";", "\\;");
    }

    private static String unescapeText(String val) {
        return val.replace("\\n", " ")
                .replace("\\N", " ")
                .replace("\\,", ",")
                .replace("\\;", ";")
                .replace("\\\\", "\\");
    }
}
