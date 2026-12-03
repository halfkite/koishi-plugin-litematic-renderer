package dev.qqbot.standalone;

import java.util.Locale;

/**
 * Highlight mode for rendered schematic contours:
 * OFF = no highlight, ALL = whole-schematic luminous contour, RULES = per-block through-wall outlines.
 */
public enum BlockHighlightMode {
    OFF("off"),
    ALL("all"),
    RULES("rules");

    private final String serialized;

    BlockHighlightMode(String serialized) {
        this.serialized = serialized;
    }

    public String serialized() {
        return serialized;
    }

    public static BlockHighlightMode fromString(String value) {
        if (value == null) {
            return OFF;
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "all" -> ALL;
            case "rules" -> RULES;
            default -> OFF;
        };
    }
}
