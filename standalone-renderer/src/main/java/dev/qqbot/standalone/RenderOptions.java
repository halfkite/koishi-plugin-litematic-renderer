package dev.qqbot.standalone;

import java.util.List;

/**
 * Software renderer configuration passed by callers such as the CLI or gpu-render-agent.
 */
public record RenderOptions(
        boolean includeBeaconBeams,
        boolean smoothLighting,
        boolean nightVision,
        int nightVisionLevel,
        BlockHighlightMode blockHighlightMode,
        int blockHighlightAllColor,
        List<BlockHighlightRule> blockHighlights,
        float blockHighlightThickness,
        float blockHighlightSpread
) {
    public static final RenderOptions DEFAULT = new RenderOptions(
            true, true, false, 15, BlockHighlightMode.OFF, BlockHighlightRule.DEFAULT_COLOR_ARGB, List.of(),
            BlockOutlineCompositor.DEFAULT_THICKNESS, BlockOutlineCompositor.DEFAULT_SPREAD);
    public static final RenderOptions CLIENTLESS_DEFAULT = new RenderOptions(
            false, true, false, 15, BlockHighlightMode.OFF, BlockHighlightRule.DEFAULT_COLOR_ARGB, List.of(),
            BlockOutlineCompositor.DEFAULT_THICKNESS, BlockOutlineCompositor.DEFAULT_SPREAD);

    public RenderOptions(boolean includeBeaconBeams, boolean smoothLighting, boolean nightVision, int nightVisionLevel) {
        this(includeBeaconBeams, smoothLighting, nightVision, nightVisionLevel,
                BlockHighlightMode.OFF, BlockHighlightRule.DEFAULT_COLOR_ARGB, List.of(),
                BlockOutlineCompositor.DEFAULT_THICKNESS, BlockOutlineCompositor.DEFAULT_SPREAD);
    }

    public RenderOptions(boolean includeBeaconBeams, boolean smoothLighting, boolean nightVision,
                         int nightVisionLevel, List<BlockHighlightRule> blockHighlights) {
        this(includeBeaconBeams, smoothLighting, nightVision, nightVisionLevel,
                (blockHighlights == null || blockHighlights.isEmpty())
                        ? BlockHighlightMode.OFF
                        : BlockHighlightMode.RULES,
                BlockHighlightRule.DEFAULT_COLOR_ARGB,
                blockHighlights,
                BlockOutlineCompositor.DEFAULT_THICKNESS,
                BlockOutlineCompositor.DEFAULT_SPREAD);
    }

    public RenderOptions(boolean includeBeaconBeams, boolean smoothLighting, boolean nightVision,
                         int nightVisionLevel, BlockHighlightMode blockHighlightMode,
                         int blockHighlightAllColor, List<BlockHighlightRule> blockHighlights) {
        this(includeBeaconBeams, smoothLighting, nightVision, nightVisionLevel,
                blockHighlightMode, blockHighlightAllColor, blockHighlights,
                BlockOutlineCompositor.DEFAULT_THICKNESS, BlockOutlineCompositor.DEFAULT_SPREAD);
    }

    public RenderOptions {
        nightVisionLevel = Math.max(1, Math.min(15, nightVisionLevel));
        blockHighlightMode = blockHighlightMode == null ? BlockHighlightMode.OFF : blockHighlightMode;
        blockHighlightAllColor = 0xFF000000 | (blockHighlightAllColor & 0xFFFFFF);
        blockHighlights = blockHighlights == null ? List.of() : List.copyOf(blockHighlights);
        blockHighlightThickness = BlockOutlineCompositor.clampThickness(blockHighlightThickness);
        blockHighlightSpread = BlockOutlineCompositor.clampSpread(blockHighlightSpread);
    }

    public boolean hasBlockHighlights() {
        return hasWholeSchematicHighlight() || hasRuleBlockHighlights();
    }

    public boolean hasWholeSchematicHighlight() {
        return blockHighlightMode == BlockHighlightMode.ALL;
    }

    public boolean hasRuleBlockHighlights() {
        return blockHighlightMode == BlockHighlightMode.RULES && !blockHighlights.isEmpty();
    }
}
