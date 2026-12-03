package dev.qqbot.gpuagent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** 投影与结构文件格式、后缀名及命名空间辅助判定。 */
final class ProjectionFormats {
    enum Format {
        LITEMATIC("Litematic", "投影"),
        VANILLA_STRUCTURE("原版结构 (.nbt)", "原版结构(.nbt)"),
        CREATE_BLUEPRINT("机械动力蓝图 (.nbt)", "机械动力蓝图(.nbt)"),
        SPONGE_SCHEMATIC("WorldEdit 蓝图 (.schem)", "WE蓝图(.schem)");

        private final String displayName;
        private final String compactLabel;

        Format(String displayName, String compactLabel) {
            this.displayName = displayName;
            this.compactLabel = compactLabel;
        }

        String displayName() { return displayName; }
        String compactLabel() { return compactLabel; }
    }

    private ProjectionFormats() {}

    static boolean isSupportedFilename(String value) {
        if (value == null || value.isBlank()) return false;
        String path = value.toLowerCase(Locale.ROOT).split("[?#]", 2)[0];
        return path.endsWith(".litematic") || path.endsWith(".nbt") || path.endsWith(".schem");
    }

    static boolean isSupportedPath(Path path) {
        return path != null && Files.isRegularFile(path) && isSupportedFilename(path.getFileName().toString());
    }

    static String extensionOf(String filename) {
        if (filename == null) return "";
        String lower = filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".litematic")) return filename.substring(filename.length() - ".litematic".length());
        if (lower.endsWith(".nbt")) return filename.substring(filename.length() - ".nbt".length());
        if (lower.endsWith(".schem")) return filename.substring(filename.length() - ".schem".length());
        return "";
    }

    static String stripExtension(String filename) {
        if (filename == null || filename.isBlank()) return "schematic";
        String stripped = filename.replaceFirst("(?i)\\.(litematic|nbt|schem)$", "").trim();
        return stripped.isBlank() ? "schematic" : stripped;
    }

    static boolean isCreateId(String id) {
        return id != null && id.trim().toLowerCase(Locale.ROOT).startsWith("create:");
    }

    static boolean isVanillaId(String id) {
        if (id == null || id.isBlank()) return false;
        String normalized = id.trim().toLowerCase(Locale.ROOT);
        return !normalized.contains(":") || normalized.startsWith("minecraft:");
    }
}
