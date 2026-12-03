package dev.qqbot.standalone;

import java.util.List;
import java.util.Locale;

/**
 * Block highlight matching rule modeled after halfmasa's BlockGlowService / EntityGlowRule,
 * defaulting to white (#FFFFFF) silhouettes and supporting exact IDs or '*' wildcards.
 */
public record BlockHighlightRule(String pattern, int colorArgb) {
    public static final int DEFAULT_COLOR_ARGB = 0xFFFFFFFF;
    public static final String DEFAULT_COLOR_HEX = "#FFFFFF";

    public BlockHighlightRule {
        pattern = normalizePattern(pattern);
        colorArgb = 0xFF000000 | (colorArgb & 0xFFFFFF);
    }

    /** Normalizes a rule pattern: trims, lowercases, and defaults bare names to minecraft:. */
    public static String normalizePattern(String input) {
        if (input == null) {
            return "";
        }
        String trimmed = input.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            return "";
        }
        if (!trimmed.contains(":") && !trimmed.startsWith("*")) {
            return "minecraft:" + trimmed;
        }
        return trimmed;
    }

    /** Normalizes a concrete block registry ID (defaults bare IDs to minecraft:). */
    public static String normalizeBlockId(String blockId) {
        if (blockId == null) {
            return "";
        }
        String trimmed = blockId.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            return "";
        }
        return trimmed.contains(":") ? trimmed : "minecraft:" + trimmed;
    }

    /**
     * Parses #RRGGBB, RRGGBB, #AARRGGBB, or AARRGGBB into an opaque 0xFFRRGGBB color,
     * returning {@code fallback} if the input is null, blank, or invalid.
     */
    public static int parseColorArgb(String input, int fallback) {
        int safeFallback = 0xFF000000 | (fallback & 0xFFFFFF);
        if (input == null) {
            return safeFallback;
        }
        String trimmed = input.trim();
        if (trimmed.isEmpty()) {
            return safeFallback;
        }
        if (trimmed.startsWith("#")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.length() == 6 && isHex(trimmed)) {
            return 0xFF000000 | Integer.parseInt(trimmed, 16);
        }
        if (trimmed.length() == 8 && isHex(trimmed)) {
            return 0xFF000000 | (int) Long.parseLong(trimmed, 16);
        }
        return safeFallback;
    }

    /**
     * Finds the highlight color for a block ID: exact rules take precedence over wildcards,
     * and within each tier the first enabled matching rule wins. Returns null if no rule matches.
     */
    public static Integer matchColor(List<BlockHighlightRule> rules, String blockId) {
        if (rules == null || rules.isEmpty() || blockId == null || blockId.isBlank()) {
            return null;
        }
        String fullId = normalizeBlockId(blockId);
        int colon = fullId.indexOf(':');
        String path = colon >= 0 ? fullId.substring(colon + 1) : fullId;

        for (BlockHighlightRule rule : rules) {
            if (rule == null || rule.pattern().isEmpty()) {
                continue;
            }
            if (rule.pattern().indexOf('*') < 0 && rule.pattern().equals(fullId)) {
                return 0xFF000000 | (rule.colorArgb() & 0xFFFFFF);
            }
        }
        for (BlockHighlightRule rule : rules) {
            if (rule == null || rule.pattern().isEmpty() || rule.pattern().indexOf('*') < 0) {
                continue;
            }
            String pattern = rule.pattern();
            if (globMatch(pattern, fullId) || (pattern.indexOf(':') < 0 && globMatch(pattern, path))) {
                return 0xFF000000 | (rule.colorArgb() & 0xFFFFFF);
            }
        }
        return null;
    }

    private static boolean isHex(String value) {
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            boolean ok = (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static boolean globMatch(String pattern, String text) {
        int p = 0;
        int t = 0;
        int star = -1;
        int match = 0;
        while (t < text.length()) {
            if (p < pattern.length() && pattern.charAt(p) == text.charAt(t)) {
                p++;
                t++;
            } else if (p < pattern.length() && pattern.charAt(p) == '*') {
                star = p++;
                match = t;
            } else if (star >= 0) {
                p = star + 1;
                t = ++match;
            } else {
                return false;
            }
        }
        while (p < pattern.length() && pattern.charAt(p) == '*') {
            p++;
        }
        return p == pattern.length();
    }
}
