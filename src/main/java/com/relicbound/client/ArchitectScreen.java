package com.relicbound.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.relicbound.RelicboundMod;
import com.relicbound.net.ArchitectSyncPayload;
import com.relicbound.net.ArchitectActionPayload;
import com.relicbound.relic.RelicManager;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.MapColor;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Relicbound Architect's Scepter studio.
 *
 * <p>A fully custom-drawn, two-column in-game UI: the left side is an
 * interactive radial builder (shape wheel, size, mode, actions) and the right
 * side is a live 3D isometric blueprint preview of the selected/hovered build
 * using the offhand/selected block as its material. Everything is rendered
 * with {@link GuiGraphicsExtractor} primitives (no raw GL or vertex consumers).
 */
public class ArchitectScreen extends Screen {
    private static final int PANEL_MAX_W = 416;
    private static final int PANEL_MAX_H = 248;
    private static final int BTN_H = 14;
    private static final int[] SIZES = {1, 3, 5, 7};
    private static final String[] ACTION_IDS = {
            "undo", "redo", "clear_fill", "preview", "material_clear", "close"
    };

    private static final int COLOR_AQUA = 0xFF55E8FF;
    private static final int COLOR_AQUA_DIM = 0xFF8CDDE8;
    private static final int COLOR_GOLD = 0xFFFFC857;
    private static final int COLOR_RED = 0xFFFF5566;
    private static final int COLOR_TEXT = 0xFFE8F4FA;
    private static final int COLOR_MUTED = 0xFF8AA6B8;

    /** Face definitions: 0=+Y, 1=-Y, 2=+Z, 3=-Z, 4=+X, 5=-X. */
    static final int[][] FACE_NORMAL = {
            {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}, {1, 0, 0}, {-1, 0, 0}
    };
    /**
     * Corner bit indices per face (bit0=+X, bit1=+Y, bit2=+Z), cyclic order:
     * [v0 (u=0,v=1), v1 (u=1,v=1), v2 (u=1,v=0), v3 (u=0,v=0)] so that
     * (v1-v0) x (v3-v0) points along the outward face normal.
     */
    static final int[][] FACE_VERTS = {
            {0b110, 0b111, 0b011, 0b010},
            {0b000, 0b001, 0b101, 0b100},
            {0b100, 0b101, 0b111, 0b110},
            {0b001, 0b000, 0b010, 0b011},
            {0b101, 0b001, 0b011, 0b111},
            {0b000, 0b100, 0b110, 0b010}
    };

    private static final int MAX_TEXTURE_CACHE = 24;
    private static final int TEX_SIZE = 16;
    /** Bumped by the client resource-reload listener whenever textures/atlases reload. */
    private static final java.util.concurrent.atomic.AtomicLong TEXTURE_CACHE_EPOCH =
            new java.util.concurrent.atomic.AtomicLong();

    private final Map<Block, BlockTexSet> textureCache = new LinkedHashMap<>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Block, BlockTexSet> eldest) {
            return size() > MAX_TEXTURE_CACHE;
        }
    };
    private long textureCacheEpoch = -1L;

    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;
    private int leftX;
    private int leftW;
    private int rightX;
    private int rightW;
    private int bodyTop;
    private int bodyBottom;
    private int footerY;

    private int summaryY;
    private int materialY;
    private int materialH;
    private int radialCX;
    private int radialCY;
    private int radialRadius;
    private int radialTop;
    private int radialBottom;
    private boolean compactShapeGrid;
    private int buttonH = BTN_H;
    private int shapeBtnW;
    private int shapeBtnH;
    private int fillInfoY;
    private int sizeY;
    private int modeY;
    private int actionRow1Y;
    private int actionRow2Y;
    private int statusY;

    private int closeX;
    private int closeY;
    private int closeW = 12;
    private int closeH = 12;

    private int viewportX;
    private int viewportY;
    private int viewportW;
    private int viewportH;
    private int canvasX;
    private int canvasY;
    private int canvasW;
    private int canvasH;
    private int previewFooterTop;

    private final int[][] shapeRects = new int[6][4];
    private final int[][] sizeRects = new int[SIZES.length][4];
    private final int[][] modeRects = new int[3][4];
    private final int[][] actionRects = new int[ACTION_IDS.length][4];

    // 3D preview camera / interaction state.
    private float previewYaw = -0.65f;
    private float previewPitch = 0.55f;
    private boolean draggingPreview;
    private long lastPreviewNanos;
    private int lastVersion = -1;

    // Reusable scratch buffers for the software voxel renderer.
    private int[] voxX = new int[400];
    private int[] voxY = new int[400];
    private int[] voxZ = new int[400];
    private float[] voxDepth = new float[400];
    private final float[] scanMin = new float[512];
    private final float[] scanMax = new float[512];

    public ArchitectScreen() {
        super(Component.literal("Architect's Scepter"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /**
     * MC 26.2: without this, Screen.extractBackground paints the
     * INWORLD_MENU_BACKGROUND texture plus a full-screen blur over the world
     * and HUD. In-game overlays must opt out so the world stays visible.
     */
    @Override
    public boolean isInGameUi() {
        return true;
    }

    @Override
    protected void init() {
        lastVersion = ArchitectClientState.version();
        draggingPreview = false;
        layout();
    }

    private void layout() {
        int marginX = width < 320 ? 8 : 16;
        int marginY = height < 200 ? 8 : 12;
        panelW = Math.max(1, Math.min(Math.max(1, width - marginX), PANEL_MAX_W));
        panelH = Math.max(1, Math.min(Math.max(1, height - marginY), PANEL_MAX_H));
        panelX = (width - panelW) / 2;
        panelY = (height - panelH) / 2;

        boolean compact = panelH < 190 || panelW < 240;
        buttonH = compact ? 11 : BTN_H;
        int pad = compact ? 6 : 8;
        int innerX = panelX + pad;
        int innerW = Math.max(0, panelW - pad * 2);
        int colGap = compact ? 4 : 6;
        int rightColW = Math.min(174, Math.max(Math.min(84, innerW), innerW * 44 / 100));
        int leftColW = Math.max(0, innerW - colGap - rightColW);
        if (leftColW < 90 && innerW > colGap + 60) {
            leftColW = Math.max(0, innerW - colGap - Math.min(60, rightColW));
            rightColW = Math.max(0, innerW - colGap - leftColW);
        }
        leftX = innerX;
        leftW = Math.max(0, leftColW);
        rightX = leftX + leftW + colGap;
        rightW = Math.max(0, panelX + panelW - pad - rightX);

        bodyTop = panelY + 20;
        footerY = panelY + panelH - (compact ? 9 : 11);
        bodyBottom = footerY - (compact ? 2 : 4);

        closeX = panelX + panelW - pad - closeW;
        closeY = panelY + 4;

        // ---- Left column vertical layout ----------------------------------
        summaryY = bodyTop;
        materialY = bodyTop + (compact ? 8 : 10);
        materialH = compact ? 14 : 18;

        statusY = bodyBottom - 8;
        actionRow2Y = statusY - (compact ? 1 : 3) - buttonH;
        actionRow1Y = actionRow2Y - (compact ? 1 : 2) - buttonH;
        modeY = actionRow1Y - (compact ? 2 : 4) - buttonH;
        sizeY = modeY - (compact ? 1 : 3) - buttonH;
        fillInfoY = sizeY - (compact ? 9 : 11);

        shapeBtnH = compact ? 11 : 13;
        radialTop = materialY + materialH + (compact ? 1 : 4);
        radialBottom = Math.max(radialTop + shapeBtnH, fillInfoY - (compact ? 2 : 4));
        int radialH = Math.max(shapeBtnH, radialBottom - radialTop);
        radialCX = leftX + leftW / 2;
        radialCY = radialTop + radialH / 2;
        radialRadius = Math.max(compact ? 6 : 18, Math.min(36, (radialH - shapeBtnH) / 2));
        shapeBtnW = Math.min(46, Math.max(20, leftW / 4));
        compactShapeGrid = radialH < 56;

        RelicManager.BuildShape[] shapes = RelicManager.BuildShape.values();
        int shapeCount = Math.min(shapes.length, shapeRects.length);
        if (compactShapeGrid) {
            int cols = 3;
            int rows = Math.max(1, (shapeCount + cols - 1) / cols);
            int gap = 2;
            int cellW = Math.max(1, (leftW - gap * (cols - 1)) / cols);
            int gridH = rows * shapeBtnH + (rows - 1) * gap;
            int startX = leftX + Math.max(0, (leftW - (cellW * cols + gap * (cols - 1))) / 2);
            int startY = radialTop + Math.max(0, (radialH - gridH) / 2);
            for (int i = 0; i < shapeRects.length; i++) {
                if (i >= shapeCount) {
                    shapeRects[i][2] = 0;
                    shapeRects[i][3] = 0;
                    continue;
                }
                int col = i % cols;
                int row = i / cols;
                shapeRects[i][0] = startX + col * (cellW + gap);
                shapeRects[i][1] = startY + row * (shapeBtnH + gap);
                shapeRects[i][2] = cellW;
                shapeRects[i][3] = shapeBtnH;
            }
        } else {
            int maxShapeX = leftX + Math.max(0, leftW - shapeBtnW);
            int maxShapeY = radialTop + Math.max(0, (radialBottom - radialTop) - shapeBtnH);
            for (int i = 0; i < shapeRects.length; i++) {
                if (i >= shapeCount) {
                    shapeRects[i][2] = 0;
                    shapeRects[i][3] = 0;
                    continue;
                }
                double angle = -Math.PI / 2.0 + i * (2.0 * Math.PI / shapeCount);
                int bx = (int) Math.round(radialCX + Math.cos(angle) * radialRadius) - shapeBtnW / 2;
                int by = (int) Math.round(radialCY + Math.sin(angle) * radialRadius) - shapeBtnH / 2;
                bx = clampCoord(bx, leftX, maxShapeX);
                by = clampCoord(by, radialTop, maxShapeY);
                shapeRects[i][0] = bx;
                shapeRects[i][1] = by;
                shapeRects[i][2] = shapeBtnW;
                shapeRects[i][3] = shapeBtnH;
            }
        }

        int sizeGap = compact ? 2 : 3;
        int sizeW = Math.max(1, (leftW - sizeGap * (SIZES.length - 1)) / SIZES.length);
        int sizeTotal = sizeW * SIZES.length + sizeGap * (SIZES.length - 1);
        int sizeStartX = leftX + Math.max(0, (leftW - sizeTotal) / 2);
        for (int i = 0; i < SIZES.length; i++) {
            sizeRects[i][0] = sizeStartX + i * (sizeW + sizeGap);
            sizeRects[i][1] = sizeY;
            sizeRects[i][2] = sizeW;
            sizeRects[i][3] = buttonH;
        }

        int modeGap = compact ? 2 : 4;
        int modeCount = Math.min(RelicManager.BuildMode.values().length, modeRects.length);
        int modeW = Math.max(1, (leftW - modeGap * (modeCount - 1)) / Math.max(1, modeCount));
        int modeTotal = modeW * modeCount + modeGap * (modeCount - 1);
        int modeStartX = leftX + Math.max(0, (leftW - modeTotal) / 2);
        for (int i = 0; i < modeRects.length; i++) {
            modeRects[i][0] = modeStartX + i * (modeW + modeGap);
            modeRects[i][1] = modeY;
            modeRects[i][2] = i < modeCount ? modeW : 0;
            modeRects[i][3] = buttonH;
        }

        int actionGap = compact ? 2 : 3;
        int cols = 3;
        int actionW = Math.max(1, (leftW - actionGap * (cols - 1)) / cols);
        int actionTotal = actionW * cols + actionGap * (cols - 1);
        int actionStartX = leftX + Math.max(0, (leftW - actionTotal) / 2);
        for (int i = 0; i < actionRects.length; i++) {
            int row = i / cols;
            int col = i % cols;
            actionRects[i][0] = actionStartX + col * (actionW + actionGap);
            actionRects[i][1] = row == 0 ? actionRow1Y : actionRow2Y;
            actionRects[i][2] = actionW;
            actionRects[i][3] = buttonH;
        }

        // ---- Right column: framed 3D preview viewport ---------------------
        viewportX = rightX;
        viewportY = bodyTop;
        viewportW = rightW;
        viewportH = Math.max(0, bodyBottom - bodyTop);

        canvasX = viewportX + 4;
        canvasY = viewportY + 24;
        canvasW = Math.max(0, viewportW - 8);
        previewFooterTop = viewportY + Math.max(0, viewportH - 52);
        canvasH = Math.max(0, previewFooterTop - 2 - canvasY);
    }

    /** Called when a fresh sync packet arrives while this screen is open. */
    public void onSync() {
        if (ArchitectClientState.version() != lastVersion) {
            rebuildWidgets();
        }
    }

    private void send(String action) {
        ClientPlayNetworking.send(new ArchitectActionPayload(action));
    }

    private static void playClick() {
        Minecraft mc = Minecraft.getInstance();
        mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK.value(), 1.0f));
    }

    // ------------------------------------------------------------------
    // Render entry point
    // ------------------------------------------------------------------

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        ArchitectSyncPayload s = ArchitectClientState.get();
        if (canvasW <= 0 || canvasH <= 0) layout();

        int hovShape = hitRect(shapeRects, mouseX, mouseY);
        int hovSizeIdx = hitRect(sizeRects, mouseX, mouseY);
        int hovMode = hitRect(modeRects, mouseX, mouseY);
        int hovAction = hitRect(actionRects, mouseX, mouseY);

        boolean hoverCanvas = in(mouseX, mouseY, canvasX, canvasY, canvasW, canvasH)
                || in(mouseX, mouseY, viewportX, viewportY, viewportW, viewportH);
        boolean hoverControl = hovShape >= 0 || hovSizeIdx >= 0 || hovMode >= 0 || hovAction >= 0
                || in(mouseX, mouseY, closeX, closeY, closeW, closeH);

        // Gentle idle drift only when the user is not dragging or hovering.
        long now = System.nanoTime();
        if (lastPreviewNanos == 0L) lastPreviewNanos = now;
        float dt = Math.min(0.05f, (now - lastPreviewNanos) / 1_000_000_000f);
        lastPreviewNanos = now;
        if (!draggingPreview && !hoverCanvas && !hoverControl) {
            previewYaw += 0.20f * dt;
            if (previewYaw > (float) (Math.PI * 2.0)) previewYaw -= (float) (Math.PI * 2.0);
        }

        int previewShape = hovShape >= 0 ? hovShape : clampOrdinal(s.shapeOrdinal(), RelicManager.BuildShape.values().length);
        int previewSize = hovSizeIdx >= 0 ? SIZES[Math.min(hovSizeIdx, SIZES.length - 1)] : Math.max(1, s.size());
        int previewMode = hovMode >= 0 ? hovMode : clampOrdinal(s.modeOrdinal(), RelicManager.BuildMode.values().length);
        boolean previewing = !draggingPreview && (hovShape >= 0 || hovSizeIdx >= 0 || hovMode >= 0);

        ResolvedMaterial mat = resolveMaterial(s);
        int[] fillDims = fillDimsFromState(s);

        drawPanel(g, s, mouseX, mouseY);
        drawLeftColumn(g, s, mat, mouseX, mouseY, hovShape, hovSizeIdx, hovMode, hovAction, fillDims);
        drawPreview(g, mat, previewShape, previewSize, previewMode, previewing, mouseX, mouseY, fillDims);
        drawFooter(g);

        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    // ------------------------------------------------------------------
    // Panel chrome
    // ------------------------------------------------------------------

    private void drawPanel(GuiGraphicsExtractor g, ArchitectSyncPayload s, int mouseX, int mouseY) {
        g.fill(panelX + 4, panelY + 5, panelX + panelW + 4, panelY + panelH + 5, 0x44000000);
        g.fill(panelX + 2, panelY + 3, panelX + panelW + 2, panelY + panelH + 3, 0x2A000000);

        g.fillGradient(panelX, panelY, panelX + panelW, panelY + panelH, 0xF00B111A, 0xF2121826);
        g.outline(panelX, panelY, panelW, panelH, 0xFF2D9DB8);
        g.outline(panelX + 1, panelY + 1, panelW - 2, panelH - 2, 0xFF172A3A);

        // Aqua header accent line and obsidian bevel.
        g.fill(panelX + 1, panelY + 1, panelX + panelW - 1, panelY + 3, 0xFF3BC8E0);
        g.fill(panelX + 1, panelY + panelH - 3, panelX + panelW - 1, panelY + panelH - 1, 0xFF1A5369);

        // Corner brackets.
        drawCorner(g, panelX, panelY, 1, 1, 10, COLOR_AQUA);
        drawCorner(g, panelX + panelW, panelY, -1, 1, 10, COLOR_AQUA);
        drawCorner(g, panelX, panelY + panelH, 1, -1, 10, COLOR_AQUA);
        drawCorner(g, panelX + panelW, panelY + panelH, -1, -1, 10, COLOR_AQUA);

        // Header / footer separators.
        g.fill(panelX + 8, panelY + 17, panelX + panelW - 8, panelY + 18, 0x66325C74);
        g.fill(panelX + 8, footerY - 2, panelX + panelW - 8, footerY - 1, 0x66325C74);

        // Vertical divider between the controls and the preview.
        int dividerX = rightX - 3;
        if (dividerX > leftX + 20) {
            g.fill(dividerX, bodyTop + 2, dividerX + 1, bodyBottom - 2, 0x33325C74);
        }

        // Header title + close button.
        String titleText = "\u2726 ARCHITECT'S SCEPTER";
        int titleMaxW = Math.max(20, closeX - (panelX + 10) - 6);
        g.text(font, trim(titleText, titleMaxW), panelX + 10, panelY + 5, 0xFF66F2FF, true);

        boolean hoverClose = in(mouseX, mouseY, closeX, closeY, closeW, closeH);
        g.fill(closeX, closeY, closeX + closeW, closeY + closeH,
                hoverClose ? 0xFF5A1F2A : 0x33101826);
        g.outline(closeX, closeY, closeW, closeH, hoverClose ? 0xFFFF6B7F : 0xFF2C6E86);
        g.centeredText(font, "\u2715", closeX + closeW / 2, closeY + 2,
                hoverClose ? 0xFFFF9AA8 : 0xFF8CDDE8);
    }

    private void drawFooter(GuiGraphicsExtractor g) {
        String hint = "Right-click: build  \u2022  R: menu  \u2022  MMB: pick";
        g.centeredText(font, trim(hint, Math.max(20, panelW - 16)),
                panelX + panelW / 2, footerY, 0xFF6F7C94);
    }

    // ------------------------------------------------------------------
    // Left column: interactive radial builder controls
    // ------------------------------------------------------------------

    private void drawLeftColumn(GuiGraphicsExtractor g, ArchitectSyncPayload s, ResolvedMaterial mat,
                                int mouseX, int mouseY, int hovShape, int hovSizeIdx,
                                int hovMode, int hovAction, int[] fillDims) {
        RelicManager.BuildShape[] shapes = RelicManager.BuildShape.values();

        // Summary line.
        String info = shapeLabel(s.shapeOrdinal()) + "  |  Size " + s.size() + "  |  " + modeLabel(s.modeOrdinal());
        g.text(font, trim(info, Math.max(0, leftW - 2)), leftX, summaryY, 0xFFBFE7F2, false);

        drawMaterialPill(g, s, mat, fillDims);

        // Radial spokes + hub behind the shape buttons (normal layout only;
        // compact high-GUI-scale layout uses a non-overlapping 3x2 grid).
        if (!compactShapeGrid) {
            for (int i = 0; i < shapes.length && i < shapeRects.length; i++) {
                if (shapeRects[i][2] <= 0) continue;
                int bx = shapeRects[i][0] + shapeRects[i][2] / 2;
                int by = shapeRects[i][1] + shapeRects[i][3] / 2;
                boolean active = s.shapeOrdinal() == i;
                boolean hover = hovShape == i;
                int spokeColor = active ? 0x9955E8FF : (hover ? 0x7755E8FF : 0x333A6A80);
                drawLine(g, radialCX, radialCY, bx, by, spokeColor,
                        leftX, radialTop, leftX + leftW, radialBottom);
            }
            g.outline(radialCX - 3, radialCY - 3, 6, 6, 0xAA3C9CB4);
            g.fill(radialCX - 2, radialCY - 2, radialCX + 2, radialCY + 2, COLOR_AQUA);
        }

        // Shape wheel buttons.
        for (int i = 0; i < shapes.length && i < shapeRects.length; i++) {
            if (shapeRects[i][2] <= 0) continue;
            boolean active = s.shapeOrdinal() == i;
            boolean hover = hovShape == i;
            drawPill(g, shapeRects[i][0], shapeRects[i][1], shapeRects[i][2], shapeRects[i][3],
                    shapes[i].label, active, hover, COLOR_AQUA, false);
        }

        // Fill corner indicator line: dimensions/count are derived live from A+B
        // and clamped to builderMaxFillBlocks by fillDimsFromState.
        BlockPos a = ArchitectClientState.parsePos(s.fillA());
        BlockPos b = ArchitectClientState.parsePos(s.fillB());
        int[] fill = fillDims != null ? fillDims : fillDimsFromState(s);
        if (a != null && b != null) {
            int total = fill[0] * fill[1] * fill[2];
            String fillText = "Fill " + fill[0] + "\u00D7" + fill[1] + "\u00D7" + fill[2]
                    + " \u2022 " + total + " blocks";
            g.centeredText(font, trim(fillText, Math.max(0, leftW - 2)),
                    leftX + leftW / 2, fillInfoY, 0xFF8CE4F2);
        } else if (a != null) {
            g.centeredText(font, trim("Corner A " + fmt(a) + " \u2022 click B", Math.max(0, leftW - 2)),
                    leftX + leftW / 2, fillInfoY, 0xFF8CE4F2);
        } else if (b != null) {
            g.centeredText(font, trim("Corner B " + fmt(b) + " \u2022 click A", Math.max(0, leftW - 2)),
                    leftX + leftW / 2, fillInfoY, 0xFF8CE4F2);
        }

        // Size selector.
        for (int i = 0; i < SIZES.length; i++) {
            if (sizeRects[i][2] <= 0) continue;
            boolean active = s.size() == SIZES[i];
            boolean hover = hovSizeIdx == i;
            drawPill(g, sizeRects[i][0], sizeRects[i][1], sizeRects[i][2], sizeRects[i][3],
                    "Size " + SIZES[i], active, hover, COLOR_AQUA, false);
        }

        // Mode selector.
        RelicManager.BuildMode[] modes = RelicManager.BuildMode.values();
        for (int i = 0; i < modes.length && i < modeRects.length; i++) {
            if (modeRects[i][2] <= 0) continue;
            boolean active = s.modeOrdinal() == i;
            boolean hover = hovMode == i;
            int accent = modeAccent(i);
            drawPill(g, modeRects[i][0], modeRects[i][1], modeRects[i][2], modeRects[i][3],
                    modes[i].label, active, hover, accent, false);
        }

        // Action buttons (two rows of three).
        String[] actionLabels = {
                "Undo", "Redo", "Clear",
                s.preview() ? "Preview ON" : "Preview OFF", "Mat", "Close"
        };
        for (int i = 0; i < actionRects.length; i++) {
            if (actionRects[i][2] <= 0) continue;
            boolean active = ("preview".equals(ACTION_IDS[i]) && s.preview())
                    || ("material_clear".equals(ACTION_IDS[i]) && !s.materialId().isEmpty());
            boolean hover = hovAction == i;
            boolean danger = "close".equals(ACTION_IDS[i]);
            drawPill(g, actionRects[i][0], actionRects[i][1], actionRects[i][2], actionRects[i][3],
                    actionLabels[i], active, hover, COLOR_AQUA, danger);
        }

        // Status / mode hint line at the bottom of the left column.
        String statusLine;
        int statusColor;
        if (s.status() != null && !s.status().isEmpty()) {
            statusLine = s.status();
            statusColor = 0xFFFFDD66;
        } else {
            statusLine = modeHint(s.modeOrdinal(), s.shapeOrdinal());
            statusColor = 0xFF6F8FA3;
        }
        g.centeredText(font, trim(statusLine, Math.max(20, leftW - 2)),
                leftX + leftW / 2, statusY, statusColor);
    }

    private void drawMaterialPill(GuiGraphicsExtractor g, ArchitectSyncPayload s, ResolvedMaterial mat,
                                  int[] fillDims) {
        int x = leftX;
        int y = materialY;
        int w = leftW;
        int h = materialH;

        g.fill(x, y, x + w, y + h, 0xCC0B141E);
        g.outline(x, y, w, h, mat.placeholder ? 0xCCFFB454 : 0xFF2B5A70);

        if (!mat.stack.isEmpty()) {
            g.item(mat.stack, x + 3, y + 1);
        }

        int need = neededBlocks(s.shapeOrdinal(), s.size(), s.modeOrdinal(), fillDims);
        String countText = mat.unlimited ? "\u221E" : "x" + mat.have;
        int countColor;
        if (mat.placeholder) {
            countColor = 0xFFFF8A7A;
        } else if (mat.unlimited || mat.have >= need) {
            countColor = 0xFF7BE39A;
        } else if (mat.have > 0) {
            countColor = 0xFFFFC857;
        } else {
            countColor = 0xFFFF6B7F;
        }
        int countW = font.width(countText);
        int countX = x + w - 5 - countW;

        String name = mat.placeholder
                ? "Hold block in offhand"
                : mat.name + (mat.offhand ? " (Offhand)" : "");
        int nameX = x + 22;
        int nameMaxW = Math.max(0, countX - 4 - nameX);
        g.text(font, trim(name, nameMaxW), nameX, y + 5,
                mat.placeholder ? 0xFFFFB454 : COLOR_TEXT, false);
        g.text(font, countText, countX, y + 5, countColor, false);
    }

    private void drawPill(GuiGraphicsExtractor g, int x, int y, int w, int h, String label,
                          boolean active, boolean hover, int accent, boolean danger) {
        int fillColor;
        int borderColor;
        int textColor;
        if (hover && danger) {
            fillColor = 0xFF5A1F2A;
            borderColor = 0xFFFF6B7F;
            textColor = 0xFFFFB0BD;
        } else if (active) {
            if (accent == COLOR_RED) {
                fillColor = 0xFF35141C;
            } else if (accent == COLOR_GOLD) {
                fillColor = 0xFF3A2E14;
            } else {
                fillColor = 0xFF123543;
            }
            borderColor = accent;
            textColor = 0xFFF4FDFF;
        } else if (hover) {
            fillColor = 0xFF1B2B3B;
            borderColor = accent;
            textColor = 0xFFF0FAFF;
        } else if (danger) {
            fillColor = 0xCC1A141C;
            borderColor = 0xFF4A3038;
            textColor = 0xFFD9B0B8;
        } else {
            fillColor = 0xCC121B26;
            borderColor = 0xFF2E475C;
            textColor = 0xFFB8C7D9;
        }

        g.fill(x, y, x + w, y + h, fillColor);
        if (active) {
            g.fill(x + 1, y + 1, x + w - 1, y + 2, accent);
        }
        g.outline(x, y, w, h, borderColor);
        g.centeredText(font, trim(label, Math.max(4, w - 4)), x + w / 2, y + (h - 8) / 2, textColor);
    }

    private static int modeAccent(int modeOrdinal) {
        if (modeOrdinal == RelicManager.BuildMode.REPLACE.ordinal()) return COLOR_GOLD;
        if (modeOrdinal == RelicManager.BuildMode.ERASE.ordinal()) return COLOR_RED;
        return COLOR_AQUA;
    }

    private static String modeHint(int modeOrdinal, int shapeOrdinal) {
        if (modeOrdinal == RelicManager.BuildMode.ERASE.ordinal()) return "Erase removes blocks (no material)";
        if (modeOrdinal == RelicManager.BuildMode.REPLACE.ordinal()) return "Replace swaps existing blocks in place";
        if (shapeOrdinal == RelicManager.BuildShape.FILL.ordinal()) return "Fill needs Corner A and Corner B";
        return "Place builds into air / replaceable blocks";
    }

    // ------------------------------------------------------------------
    // Right column: framed 3D isometric preview
    // ------------------------------------------------------------------

    private void drawPreview(GuiGraphicsExtractor g, ResolvedMaterial mat,
                             int previewShape, int previewSize, int previewMode,
                             boolean previewing, int mouseX, int mouseY, int[] fillDims) {
        if (viewportW <= 0 || viewportH <= 0) return;
        int[] dims = shapeDims(previewShape, previewSize, fillDims);
        int totalBlocks = dims[0] * dims[1] * dims[2];
        // Viewport frame.
        g.fill(viewportX, viewportY, viewportX + viewportW, viewportY + viewportH, 0xE60A1018);
        g.outline(viewportX, viewportY, viewportW, viewportH, 0xFF2C6E86);
        g.outline(viewportX + 1, viewportY + 1, viewportW - 2, viewportH - 2, 0xFF152838);
        g.fill(viewportX + 1, viewportY + 1, viewportX + viewportW - 1, viewportY + 2, 0x993BC8E0);

        drawCorner(g, viewportX, viewportY, 1, 1, 7, COLOR_AQUA);
        drawCorner(g, viewportX + viewportW, viewportY, -1, 1, 7, COLOR_AQUA);
        drawCorner(g, viewportX, viewportY + viewportH, 1, -1, 7, COLOR_AQUA);
        drawCorner(g, viewportX + viewportW, viewportY + viewportH, -1, -1, 7, COLOR_AQUA);

        // Header: title + mode badge, then drag hint.
        String label = "3D BLUEPRINT PREVIEW";
        int labelX = viewportX + 5;
        int labelY = viewportY + 4;
        String badge = previewMode == RelicManager.BuildMode.REPLACE.ordinal() ? "SWAP"
                : (previewMode == RelicManager.BuildMode.ERASE.ordinal() ? "ERASE" : "PLACE");
        int badgeColor = previewMode == RelicManager.BuildMode.REPLACE.ordinal() ? 0xCCFFC857
                : (previewMode == RelicManager.BuildMode.ERASE.ordinal() ? 0xCCFF6B7F : 0xAA66DDF0);
        int badgeW = font.width(badge);
        int badgeX = viewportX + viewportW - 5 - badgeW;
        int labelMaxW = badgeX - labelX - 4;
        if (labelMaxW >= 24) {
            g.text(font, trim(label, labelMaxW), labelX, labelY, 0xFF8CF3FF, true);
            g.text(font, badge, badgeX, labelY, badgeColor, true);
        } else {
            g.text(font, trim(label, Math.max(10, viewportW - 10)), labelX, labelY, 0xFF8CF3FF, true);
        }
        String hint = "drag to spin";
        int hintX = viewportX + viewportW - 5 - font.width(hint);
        if (hintX > viewportX + 5) {
            g.text(font, hint, hintX, viewportY + 13, 0xFF5B7C8E, false);
        }

        // Canvas backdrop.
        g.fillGradient(canvasX, canvasY, canvasX + canvasW, canvasY + canvasH, 0xFF0B1520, 0xFF060A10);

        if (canvasW > 0 && canvasH > 0) {
            g.enableScissor(canvasX, canvasY, canvasX + canvasW, canvasY + canvasH);
            try {
                drawVoxelScene(g, previewShape, previewSize, previewMode, mat.block, fillDims);
            } finally {
                g.disableScissor();
            }
        }

        // Crisp canvas border drawn after scissor.
        g.outline(canvasX, canvasY, canvasW, canvasH, 0xFF1B3444);

        // Subtle live-hover "Previewing" label.
        if (previewing) {
            String desc = shapeLabel(previewShape) + " "
                    + dims[0] + "\u00D7" + dims[1] + "\u00D7" + dims[2];
            String text = "Previewing: " + desc + " \u2022 " + modeLabel(previewMode);
            text = trim(text, Math.max(0, canvasW - 8));
            int tw = font.width(text);
            g.fill(canvasX + 2, canvasY + 2, canvasX + tw + 8, canvasY + 13, 0xAA08121C);
            g.text(font, text, canvasX + 5, canvasY + 4, 0xCC9EE8F4, false);
        }

        // Readout footer inside the preview panel.
        g.fill(viewportX + 4, previewFooterTop - 1, viewportX + viewportW - 4, previewFooterTop, 0x88325C74);

        if (!mat.stack.isEmpty()) {
            g.item(mat.stack, viewportX + 5, previewFooterTop + 4);
        }
        String name = mat.placeholder
                ? mat.name
                : mat.name + (mat.offhand ? " (Offhand)" : "");
        g.text(font, trim(name, Math.max(0, viewportW - 30)),
                viewportX + 24, previewFooterTop + 6,
                mat.placeholder ? 0xFFFFC857 : COLOR_TEXT, true);

        String dimsText = shapeLabel(previewShape) + " " + dims[0] + "\u00D7" + dims[1] + "\u00D7" + dims[2]
                + " \u2022 " + totalBlocks + " blocks";
        g.text(font, trim(dimsText, Math.max(0, viewportW - 12)),
                viewportX + 6, previewFooterTop + 23, 0xFFBFD8E6, false);

        int need = neededBlocks(previewShape, previewSize, previewMode, fillDims);
        String haveText = mat.unlimited ? "Have: Creative" : "Have: " + mat.have;
        int haveColor;
        if (mat.placeholder) {
            haveColor = 0xFFFF6B7F;
        } else if (mat.unlimited || mat.have >= need) {
            haveColor = 0xFF7BE39A;
        } else if (mat.have > 0) {
            haveColor = 0xFFFFC857;
        } else {
            haveColor = 0xFFFF6B7F;
        }
        g.text(font, trim(haveText, Math.max(10, viewportW - 12)),
                viewportX + 6, previewFooterTop + 33, haveColor, false);

        if (mat.placeholder) {
            g.text(font, trim("Hold block in offhand", Math.max(10, viewportW - 12)),
                    viewportX + 6, previewFooterTop + 43, 0xFFFFB454, false);
        } else {
            int modeColor = previewMode == RelicManager.BuildMode.REPLACE.ordinal() ? COLOR_GOLD
                    : (previewMode == RelicManager.BuildMode.ERASE.ordinal() ? 0xFFFF6B7F : 0xFF6FDCEE);
            String modeText = "Mode: " + modeLabel(previewMode);
            g.text(font, trim(modeText, Math.max(10, viewportW - 12)),
                    viewportX + 6, previewFooterTop + 43, modeColor, false);
        }
    }

    // ------------------------------------------------------------------
    // Software 3D voxel renderer (orthographic isometric, painter's order)
    // ------------------------------------------------------------------

    static final class Camera {
        final float cosY;
        final float sinY;
        final float cosP;
        final float sinP;
        final float scale;
        final float ox;
        final float oy;
        final float camX;
        final float camY;
        final float camZ;

        Camera(float yaw, float pitch, float scale, float ox, float oy) {
            this.cosY = (float) Math.cos(yaw);
            this.sinY = (float) Math.sin(yaw);
            this.cosP = (float) Math.cos(pitch);
            this.sinP = (float) Math.sin(pitch);
            this.scale = scale;
            this.ox = ox;
            this.oy = oy;
            this.camX = sinY * cosP;
            this.camY = sinP;
            this.camZ = cosY * cosP;
        }

        float projX(float x, float y, float z) {
            return ox + (x * cosY - z * sinY) * scale;
        }

        float projY(float x, float y, float z) {
            return oy + (-y * cosP + (x * sinY + z * cosY) * sinP) * scale;
        }

        float depth(float x, float y, float z) {
            return x * camX + y * camY + z * camZ;
        }
    }

    /**
     * Fits the orthographic preview camera to a {@code sx x sy x sz} voxel shape
     * inside the canvas rectangle. Package-private so preview math tests can
     * exercise the exact same framing as the live renderer.
     */
    static Camera fitCamera(float yaw, float pitch, int sx, int sy, int sz,
                            int canvasX, int canvasY, int canvasW, int canvasH) {
        Camera base = new Camera(yaw, pitch, 1f, 0f, 0f);
        float hx = sx * 0.5f;
        float hy = sy * 0.5f;
        float hz = sz * 0.5f;
        float minPx = Float.POSITIVE_INFINITY;
        float maxPx = Float.NEGATIVE_INFINITY;
        float minPy = Float.POSITIVE_INFINITY;
        float maxPy = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < 8; i++) {
            float x = (i & 1) != 0 ? hx : -hx;
            float y = (i & 2) != 0 ? hy : -hy;
            float z = (i & 4) != 0 ? hz : -hz;
            float px = base.projX(x, y, z);
            float py = base.projY(x, y, z);
            if (px < minPx) minPx = px;
            if (px > maxPx) maxPx = px;
            if (py < minPy) minPy = py;
            if (py > maxPy) maxPy = py;
        }
        float projW = Math.max(0.001f, maxPx - minPx);
        float projH = Math.max(0.001f, maxPy - minPy);

        float topInset = 12f;
        float bottomInset = 5f;
        float sideInset = 6f;
        float availW = Math.max(8f, canvasW - sideInset * 2f);
        float availH = Math.max(8f, canvasH - topInset - bottomInset);
        float scale = Math.min(availW / projW, availH / projH);
        scale = Math.max(2.5f, Math.min(30f, scale));

        float centerX = canvasX + canvasW * 0.5f;
        float centerY = canvasY + topInset + availH * 0.5f;
        float ox = centerX - (minPx + maxPx) * 0.5f * scale;
        float oy = centerY - (minPy + maxPy) * 0.5f * scale;
        return new Camera(yaw, pitch, scale, ox, oy);
    }

    private void drawVoxelScene(GuiGraphicsExtractor g, int shapeOrdinal, int size,
                                int modeOrdinal, Block block, int[] fillDims) {
        if (canvasW <= 0 || canvasH <= 0) return;
        RelicManager.BuildShape[] allShapes = RelicManager.BuildShape.values();
        RelicManager.BuildShape shape = shapeOrdinal >= 0 && shapeOrdinal < allShapes.length
                ? allShapes[shapeOrdinal] : RelicManager.BuildShape.PLANE;
        RelicManager.BuildMode[] allModes = RelicManager.BuildMode.values();
        RelicManager.BuildMode mode = modeOrdinal >= 0 && modeOrdinal < allModes.length
                ? allModes[modeOrdinal] : RelicManager.BuildMode.PLACE;

        int[] dims = shapeDims(shapeOrdinal, size, fillDims);
        int sx = dims[0];
        int sy = dims[1];
        int sz = dims[2];

        Camera cam = fitCamera(previewYaw, previewPitch, sx, sy, sz,
                canvasX, canvasY, canvasW, canvasH);
        BlockTexSet blockTex = blockTextureSet(block);

        // Faint isometric ground grid under the structure (at bottom of minY).
        float baseY = -(sy - 1) * 0.5f - 0.5f;
        int gx0 = (int) Math.floor(-sx * 0.5f - 1f);
        int gx1 = (int) Math.ceil(sx * 0.5f + 1f);
        int gz0 = (int) Math.floor(-sz * 0.5f - 1f);
        int gz1 = (int) Math.ceil(sz * 0.5f + 1f);
        int gridColor = 0x2E5AA0B8;
        int axisColor = 0x444E9BB5;
        for (int x = gx0; x <= gx1; x++) {
            drawProjectedLine(g, cam, x, baseY, gz0, x, baseY, gz1, x == 0 ? axisColor : gridColor);
        }
        for (int z = gz0; z <= gz1; z++) {
            drawProjectedLine(g, cam, gx0, baseY, z, gx1, baseY, z, z == 0 ? axisColor : gridColor);
        }

        // Build voxel list for the preview shape.
        int maxCount = sx * sy * sz;
        if (voxX.length < maxCount) {
            voxX = new int[maxCount];
            voxY = new int[maxCount];
            voxZ = new int[maxCount];
            voxDepth = new float[maxCount];
        }
        int count = 0;
        float centerOffX = (sx - 1) * 0.5f;
        float centerOffY = (sy - 1) * 0.5f;
        float centerOffZ = (sz - 1) * 0.5f;
        boolean hollowCube = shape == RelicManager.BuildShape.CUBE && sx >= 3 && sy >= 3 && sz >= 3;
        for (int x = 0; x < sx; x++) {
            for (int y = 0; y < sy; y++) {
                for (int z = 0; z < sz; z++) {
                    if (hollowCube && x > 0 && x < sx - 1 && y > 0 && y < sy - 1 && z > 0 && z < sz - 1) {
                        continue;
                    }
                    float wx = x - centerOffX;
                    float wy = y - centerOffY;
                    float wz = z - centerOffZ;
                    voxX[count] = x;
                    voxY[count] = y;
                    voxZ[count] = z;
                    voxDepth[count] = cam.depth(wx, wy, wz);
                    count++;
                }
            }
        }

        // Primitive insertion sort by view depth (far -> near).
        for (int i = 1; i < count; i++) {
            int tx = voxX[i];
            int ty = voxY[i];
            int tz = voxZ[i];
            float td = voxDepth[i];
            int j = i - 1;
            while (j >= 0 && voxDepth[j] > td) {
                voxX[j + 1] = voxX[j];
                voxY[j + 1] = voxY[j];
                voxZ[j + 1] = voxZ[j];
                voxDepth[j + 1] = voxDepth[j];
                j--;
            }
            voxX[j + 1] = tx;
            voxY[j + 1] = ty;
            voxZ[j + 1] = tz;
            voxDepth[j + 1] = td;
        }

        float[] cornerPx = new float[8];
        float[] cornerPy = new float[8];
        float[] qx = new float[4];
        float[] qy = new float[4];
        int clipX0 = canvasX;
        int clipY0 = canvasY;
        int clipX1 = canvasX + canvasW;
        int clipY1 = canvasY + canvasH;

        for (int n = 0; n < count; n++) {
            int gx = voxX[n];
            int gy = voxY[n];
            int gz = voxZ[n];
            float wx = gx - centerOffX;
            float wy = gy - centerOffY;
            float wz = gz - centerOffZ;

            for (int bits = 0; bits < 8; bits++) {
                float cox = (bits & 1) != 0 ? 0.5f : -0.5f;
                float coy = (bits & 2) != 0 ? 0.5f : -0.5f;
                float coz = (bits & 4) != 0 ? 0.5f : -0.5f;
                cornerPx[bits] = cam.projX(wx + cox, wy + coy, wz + coz);
                cornerPy[bits] = cam.projY(wx + cox, wy + coy, wz + coz);
            }

            boolean highlight = shape == RelicManager.BuildShape.FILL
                    && ((gx == 0 && gy == 0 && gz == 0)
                    || (gx == sx - 1 && gy == sy - 1 && gz == sz - 1));

            for (int f = 0; f < 6; f++) {
                int[] nrm = FACE_NORMAL[f];
                int nx = nrm[0];
                int ny = nrm[1];
                int nz = nrm[2];

                // Face culling against solid neighbours (interior counts as solid).
                int ax = gx + nx;
                int ay = gy + ny;
                int az = gz + nz;
                if (ax >= 0 && ax < sx && ay >= 0 && ay < sy && az >= 0 && az < sz) {
                    continue;
                }

                // Back-face visibility test against orthographic camera direction.
                float facing = nx * cam.camX + ny * cam.camY + nz * cam.camZ;
                if (facing <= 0.0001f) continue;

                int[] verts = FACE_VERTS[f];
                for (int k = 0; k < 4; k++) {
                    int b = verts[k];
                    qx[k] = cornerPx[b];
                    qy[k] = cornerPy[b];
                }

                float factor;
                if (ny > 0) {
                    factor = 1.04f;
                } else if (ny < 0) {
                    factor = 0.55f;
                } else {
                    float screenNormalX = nx * cam.cosY - nz * cam.sinY;
                    factor = screenNormalX < 0f ? 0.86f : 0.68f;
                }

                int[] texels = ny > 0 ? blockTex.top : (ny < 0 ? blockTex.bottom : blockTex.side);
                int tintRgb = 0;
                float tintAmount = 0f;
                int modeAlpha = 0xFF;
                int edgeArgb = 0;
                if (mode == RelicManager.BuildMode.ERASE) {
                    tintRgb = 0xCC3344;
                    tintAmount = 0.55f;
                    modeAlpha = ny > 0 ? 0x9A : 0x88;
                    edgeArgb = 0xFFFF5566;
                } else if (highlight) {
                    tintRgb = 0x55FFFF;
                    tintAmount = 0.58f;
                    edgeArgb = 0xFF66FFFF;
                } else if (mode == RelicManager.BuildMode.REPLACE) {
                    tintRgb = 0xFFB060;
                    tintAmount = 0.16f;
                    edgeArgb = 0xCCFFC857;
                }

                fillTexturedQuad(g, qx, qy, texels, factor, tintRgb, tintAmount, modeAlpha,
                        clipX0, clipY0, clipX1, clipY1);
                if (edgeArgb != 0) {
                    drawQuadOutline(g, qx, qy, edgeArgb, clipX0, clipY0, clipX1, clipY1);
                }
            }
        }
    }

    private void drawProjectedLine(GuiGraphicsExtractor g, Camera cam,
                                   float x0, float y0, float z0,
                                   float x1, float y1, float z1, int color) {
        int px0 = Math.round(cam.projX(x0, y0, z0));
        int py0 = Math.round(cam.projY(x0, y0, z0));
        int px1 = Math.round(cam.projX(x1, y1, z1));
        int py1 = Math.round(cam.projY(x1, y1, z1));
        drawLine(g, px0, py0, px1, py1, color,
                canvasX, canvasY, canvasX + canvasW, canvasY + canvasH);
    }

    /**
     * Inverts the affine screen-space delta mapping for quad corners ordered
     * [v0(u=0,v=1), v1(u=1,v=1), v2(u=1,v=0), v3(u=0,v=0)].
     *
     * <p>With {@code uVec = v1-v0} and {@code vVec = v3-v0}, any screen point
     * {@code p = v0 + a*uVec + b*vVec} maps to texture coordinates
     * {@code u=a}, {@code v=1-b}. Returns {@code {det, aDx, aDy, bDx, bDy}}
     * or {@code null} when the quad is degenerate.</p>
     */
    static float[] affineQuadInverse(float[] xs, float[] ys) {
        float ux = xs[1] - xs[0];
        float uy = ys[1] - ys[0];
        float vx = xs[3] - xs[0];
        float vy = ys[3] - ys[0];
        float det = ux * vy - uy * vx;
        if (Math.abs(det) < 1E-4f) return null;
        float invDet = 1f / det;
        return new float[]{det, vy * invDet, -vx * invDet, -uy * invDet, ux * invDet};
    }

    /** Computes the horizontal min/max x intersection of a quad for each scanline row. */
    static void computeQuadScanlines(float[] xs, float[] ys, int yStart, int rows,
                                     float[] minOut, float[] maxOut) {
        for (int r = 0; r < rows; r++) {
            int y = yStart + r;
            float scanY = y + 0.5f;
            float xMin = Float.POSITIVE_INFINITY;
            float xMax = Float.NEGATIVE_INFINITY;
            for (int i = 0; i < 4; i++) {
                int j = (i + 1) & 3;
                float ay = ys[i];
                float by = ys[j];
                if ((ay <= scanY && scanY < by) || (by <= scanY && scanY < ay)) {
                    float t = (scanY - ay) / (by - ay);
                    float ix = xs[i] + (xs[j] - xs[i]) * t;
                    if (ix < xMin) xMin = ix;
                    if (ix > xMax) xMax = ix;
                }
            }
            if (xMin < xMax) {
                minOut[r] = xMin;
                maxOut[r] = xMax;
            } else {
                minOut[r] = 1f;
                maxOut[r] = 0f;
            }
        }
    }

    /** Scanline affine-textured quad fill with batched same-color horizontal runs. */
    private void fillTexturedQuad(GuiGraphicsExtractor g, float[] xs, float[] ys,
                                  int[] texels, float shadeFactor,
                                  int tintRgb, float tintAmount, int modeAlpha,
                                  int clipX0, int clipY0, int clipX1, int clipY1) {
        float[] inv = affineQuadInverse(xs, ys);
        if (inv == null) return;
        float aDx = inv[1];
        float aDy = inv[2];
        float bDx = inv[3];
        float bDy = inv[4];
        float x0 = xs[0];
        float y0 = ys[0];

        float minYf = Math.min(Math.min(ys[0], ys[1]), Math.min(ys[2], ys[3]));
        float maxYf = Math.max(Math.max(ys[0], ys[1]), Math.max(ys[2], ys[3]));
        int yStart = Math.max(clipY0, (int) Math.floor(minYf));
        int yEnd = Math.min(clipY1, (int) Math.ceil(maxYf));
        if (yEnd <= yStart) return;
        int rows = yEnd - yStart;
        if (rows > scanMin.length) rows = scanMin.length;
        if (rows > scanMax.length) rows = scanMax.length;
        computeQuadScanlines(xs, ys, yStart, rows, scanMin, scanMax);

        for (int r = 0; r < rows; r++) {
            if (scanMin[r] >= scanMax[r]) continue;
            int xa = (int) Math.ceil(scanMin[r] - 0.5f);
            int xb = (int) Math.floor(scanMax[r] - 0.5f) + 1;
            if (xb <= xa) {
                xa = Math.round((scanMin[r] + scanMax[r]) * 0.5f);
                xb = xa + 1;
            }
            xa = Math.max(clipX0, xa);
            xb = Math.min(clipX1, xb);
            if (xa >= xb) continue;

            int y = yStart + r;
            float dy = (y + 0.5f) - y0;
            float dx0 = (xa + 0.5f) - x0;
            float a = aDx * dx0 + aDy * dy;
            float b = bDx * dx0 + bDy * dy;

            int runStart = xa;
            int runColor = texturePixel(texels, a, b, shadeFactor, tintRgb, tintAmount, modeAlpha);
            for (int x = xa + 1; x < xb; x++) {
                a += aDx;
                b += bDx;
                int color = texturePixel(texels, a, b, shadeFactor, tintRgb, tintAmount, modeAlpha);
                if (color != runColor) {
                    if ((runColor >>> 24) != 0) {
                        g.fill(runStart, y, x, y + 1, runColor);
                    }
                    runStart = x;
                    runColor = color;
                }
            }
            if ((runColor >>> 24) != 0) {
                g.fill(runStart, y, xb, y + 1, runColor);
            }
        }
    }

    private static int texturePixel(int[] texels, float a, float b, float shadeFactor,
                                    int tintRgb, float tintAmount, int modeAlpha) {
        float u = a;
        float v = 1f - b;
        int tx = (int) (u * TEX_SIZE);
        int ty = (int) (v * TEX_SIZE);
        if (tx < 0) tx = 0;
        else if (tx >= TEX_SIZE) tx = TEX_SIZE - 1;
        if (ty < 0) ty = 0;
        else if (ty >= TEX_SIZE) ty = TEX_SIZE - 1;
        int texel = texels[(ty << 4) | tx];
        int texA = (texel >>> 24) & 0xFF;
        if (texA == 0 || modeAlpha == 0) return 0;
        int rgb = shadeRgb(texel & 0xFFFFFF, shadeFactor);
        if (tintAmount > 0f) rgb = blendRgb(rgb, tintRgb, tintAmount);
        int outA = (modeAlpha * texA + 127) / 255;
        return (outA << 24) | rgb;
    }

    private static void drawQuadOutline(GuiGraphicsExtractor g, float[] xs, float[] ys,
                                        int color, int clipX0, int clipY0, int clipX1, int clipY1) {
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) & 3;
            drawLine(g, Math.round(xs[i]), Math.round(ys[i]),
                    Math.round(xs[j]), Math.round(ys[j]), color,
                    clipX0, clipY0, clipX1, clipY1);
        }
    }

    /** Horizontal-span line rasterizer for grid/spoke lines (clipped). */
    private static void drawLine(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1,
                                 int color, int clipX0, int clipY0, int clipX1, int clipY1) {
        if (y0 > y1) {
            int tx = x0;
            x0 = x1;
            x1 = tx;
            int ty = y0;
            y0 = y1;
            y1 = ty;
        }
        int dy = y1 - y0;
        if (dy == 0) {
            int lo = Math.max(clipX0, Math.min(x0, x1));
            int hi = Math.min(clipX1 - 1, Math.max(x0, x1));
            if (lo <= hi && y0 >= clipY0 && y0 < clipY1) {
                g.fill(lo, y0, hi + 1, y0 + 1, color);
            }
            return;
        }
        int yStart = Math.max(clipY0, y0);
        int yEnd = Math.min(clipY1 - 1, y1);
        for (int y = yStart; y <= yEnd; y++) {
            float t0 = (y - y0) / (float) dy;
            float t1 = (Math.min(y + 1, y1) - y0) / (float) dy;
            int xa = Math.round(x0 + (x1 - x0) * t0);
            int xb = Math.round(x0 + (x1 - x0) * t1);
            int lo = Math.max(clipX0, Math.min(xa, xb));
            int hi = Math.min(clipX1 - 1, Math.max(xa, xb));
            if (lo <= hi) {
                g.fill(lo, y, hi + 1, y + 1, color);
            }
        }
    }

    // ------------------------------------------------------------------
    // Block texture sampling (16x16 ARGB tiles, cached per screen)
    // ------------------------------------------------------------------

    private static final class BlockTexSet {
        final int[] top;
        final int[] side;
        final int[] bottom;

        BlockTexSet(int[] top, int[] side, int[] bottom) {
            this.top = top;
            this.side = side;
            this.bottom = bottom;
        }
    }

    /** Called from the client resource-reload listener (F3+T / pack change). */
    public static void invalidateTextureCache() {
        TEXTURE_CACHE_EPOCH.incrementAndGet();
    }

    private void ensureTextureCacheFresh() {
        long epoch = TEXTURE_CACHE_EPOCH.get();
        if (epoch != textureCacheEpoch) {
            textureCache.clear();
            textureCacheEpoch = epoch;
        }
    }

    private BlockTexSet blockTextureSet(Block block) {
        ensureTextureCacheFresh();
        BlockTexSet cached = textureCache.get(block);
        if (cached != null) return cached;
        BlockTexSet built = buildBlockTexSet(block);
        textureCache.put(block, built);
        return built;
    }

    private static BlockTexSet buildBlockTexSet(Block block) {
        Identifier id = BuiltInRegistries.BLOCK.getKey(block);
        String namespace = id != null ? id.getNamespace() : Identifier.DEFAULT_NAMESPACE;
        String path = id != null ? id.getPath() : "stone";
        List<String> bases = textureBasePaths(path);

        int[] top = loadFaceTexture(namespace, bases, path, 0);
        int[] side = loadFaceTexture(namespace, bases, path, 1);

        List<String> bottomBases = new ArrayList<>(bases);
        if (path.equals("grass_block") || path.equals("mycelium") || path.equals("podzol")
                || path.equals("dirt_path")) {
            addUnique(bottomBases, "dirt");
        }
        int[] bottom = loadFaceTexture(namespace, bottomBases, path, 2);

        if (top == null) top = fallbackTile(block, path);
        if (side == null) side = fallbackTile(block, path + "_side");
        if (bottom == null) bottom = top;
        return new BlockTexSet(top, side, bottom);
    }

    private static List<String> textureBasePaths(String path) {
        List<String> bases = new ArrayList<>(8);
        addUnique(bases, path);
        String stripped = stripShapeSuffix(path);
        if (!stripped.equals(path)) {
            addUnique(bases, stripped);
            if (isWoodType(stripped)) addUnique(bases, stripped + "_planks");
            if (stripped.endsWith("brick")) addUnique(bases, stripped + "s");
        }
        if (path.equals("smooth_stone_slab")) addUnique(bases, "smooth_stone");
        return bases;
    }

    private static String stripShapeSuffix(String path) {
        String[] suffixes = {
                "_fence_gate", "_pressure_plate", "_trapdoor", "_stairs",
                "_slab", "_wall", "_fence", "_button", "_door"
        };
        for (String suffix : suffixes) {
            if (path.endsWith(suffix) && path.length() > suffix.length()) {
                return path.substring(0, path.length() - suffix.length());
            }
        }
        return path;
    }

    private static boolean isWoodType(String name) {
        return name.equals("oak") || name.equals("spruce") || name.equals("birch")
                || name.equals("jungle") || name.equals("acacia") || name.equals("dark_oak")
                || name.equals("mangrove") || name.equals("cherry") || name.equals("bamboo")
                || name.equals("crimson") || name.equals("warped") || name.equals("pale_oak");
    }

    private static void addUnique(List<String> list, String value) {
        if (value != null && !value.isEmpty() && !list.contains(value)) list.add(value);
    }

    private static int[] loadFaceTexture(String namespace, List<String> bases, String path, int faceType) {
        String[] suffixes;
        if (faceType == 0) {
            suffixes = new String[]{"_top", "_end", ""};
        } else if (faceType == 1) {
            suffixes = new String[]{"_side", "_front", ""};
        } else {
            suffixes = new String[]{"_bottom", "_end", ""};
        }
        int tintRgb = 0;
        if (path.equals("grass_block")) {
            if (faceType == 0) tintRgb = 0x7CBD6B;
        } else if (path.contains("leaves")) {
            tintRgb = 0x59A844;
        } else if (path.contains("water")) {
            tintRgb = 0x3F76E4;
        }
        for (String base : bases) {
            for (String suffix : suffixes) {
                int[] tex = loadBlockPng(namespace, base + suffix, tintRgb);
                if (tex != null) return tex;
            }
        }
        return null;
    }

    private static int[] loadBlockPng(String namespace, String texName, int tintRgb) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return null;
        ResourceManager rm = mc.getResourceManager();
        if (rm == null) return null;
        Identifier loc = Identifier.tryBuild(namespace, "textures/block/" + texName + ".png");
        if (loc == null) return null;
        Optional<net.minecraft.server.packs.resources.Resource> res = rm.getResource(loc);
        if (res.isEmpty()) return null;
        try (InputStream in = res.get().open(); NativeImage img = NativeImage.read(in)) {
            int w = img.getWidth();
            int h = img.getHeight();
            if (w <= 0 || h <= 0) return null;
            // Animated textures are vertical strips (e.g. 16x256): sample frame 0 only.
            int frameH = h > w ? w : h;
            int[] out = new int[TEX_SIZE * TEX_SIZE];
            for (int y = 0; y < TEX_SIZE; y++) {
                int sy = Math.min(frameH - 1, (y * frameH) / TEX_SIZE);
                for (int x = 0; x < TEX_SIZE; x++) {
                    int sx = Math.min(w - 1, (x * w) / TEX_SIZE);
                    // MC 26.2 NativeImage.getPixel(x, y) returns ARGB (ARGB.fromABGR(getPixelABGR)).
                    int argb = img.getPixel(sx, sy);
                    out[(y << 4) | x] = tintRgb != 0 ? multiplyRgb(argb, tintRgb) : argb;
                }
            }
            return out;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static int multiplyRgb(int argb, int tintRgb) {
        int a = (argb >>> 24) & 0xFF;
        int r = (((argb >>> 16) & 0xFF) * ((tintRgb >>> 16) & 0xFF) + 127) / 255;
        int g = (((argb >>> 8) & 0xFF) * ((tintRgb >>> 8) & 0xFF) + 127) / 255;
        int b = ((argb & 0xFF) * (tintRgb & 0xFF) + 127) / 255;
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static int[] fallbackTile(Block block, String path) {
        int baseRgb = blockBaseRgb(block);
        int seed = path.hashCode();
        int[] out = new int[TEX_SIZE * TEX_SIZE];
        for (int y = 0; y < TEX_SIZE; y++) {
            for (int x = 0; x < TEX_SIZE; x++) {
                int h = seed ^ (x * 0x1F1F1F1F) ^ (y * 0x045D9F3B);
                h ^= h >>> 16;
                h *= 0x45D9F3B;
                h ^= h >>> 16;
                int noise = ((h >>> 8) & 0xFF) - 128;
                float factor = 1f + noise * 0.00055f;
                if (x == 0 || y == 0) factor *= 1.08f;
                if (x == TEX_SIZE - 1 || y == TEX_SIZE - 1) factor *= 0.86f;
                out[(y << 4) | x] = 0xFF000000 | shadeRgb(baseRgb, factor);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Material resolution and helpers
    // ------------------------------------------------------------------

    private static final class ResolvedMaterial {
        final Block block;
        final ItemStack stack;
        final String name;
        final boolean offhand;
        final boolean placeholder;
        final boolean unlimited;
        final int have;

        ResolvedMaterial(Block block, ItemStack stack, String name,
                         boolean offhand, boolean placeholder, boolean unlimited, int have) {
            this.block = block;
            this.stack = stack;
            this.name = name;
            this.offhand = offhand;
            this.placeholder = placeholder;
            this.unlimited = unlimited;
            this.have = have;
        }
    }

    private static ResolvedMaterial resolveMaterial(ArchitectSyncPayload s) {
        Block block = null;
        boolean selected = false;
        if (s.materialId() != null && !s.materialId().isEmpty()) {
            Identifier id = Identifier.tryParse(s.materialId());
            if (id != null) {
                block = BuiltInRegistries.BLOCK.getOptional(id).orElse(null);
                selected = block != null;
            }
        }
        boolean offhand = false;
        if (block == null) {
            Minecraft mc = Minecraft.getInstance();
            ItemStack off = mc.player != null ? mc.player.getOffhandItem() : ItemStack.EMPTY;
            if (!off.isEmpty() && off.getItem() instanceof BlockItem blockItem) {
                block = blockItem.getBlock();
                offhand = true;
            }
        }
        boolean placeholder = false;
        if (block == null) {
            block = Blocks.POLISHED_DEEPSLATE;
            placeholder = true;
        }
        ItemStack stack = new ItemStack(block);
        String name = block.getName().getString();
        boolean unlimited = selected && s.materialCount() < 0;
        int have = countBlocks(block);
        return new ResolvedMaterial(block, stack, name, offhand, placeholder, unlimited, have);
    }

    private static int countBlocks(Block block) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return 0;
        Inventory inv = mc.player.getInventory();
        int total = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty() && stack.getItem() instanceof BlockItem bi && bi.getBlock() == block) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static int blockBaseRgb(Block block) {
        String key = "";
        Identifier id = BuiltInRegistries.BLOCK.getKey(block);
        if (id != null) key = id.getPath();
        if (key.contains("glass") && !key.contains("stained")) return 0xBFE6F4;
        if (key.contains("glowstone") || key.contains("shroomlight") || key.contains("froglight")
                || key.contains("_lamp") || key.contains("sea_lantern")) return 0xFFE58F;
        if (key.contains("leaves") || key.contains("moss") || key.equals("grass_block")) return 0x69A94C;
        if (key.contains("snow")) return 0xF0F6FA;
        if (key.contains("obsidian")) return 0x2A1F3D;
        if (key.contains("water")) return 0x3F76E4;
        if (key.contains("lava") || key.contains("magma")) return 0xD9662B;

        MapColor mapColor = block.defaultMapColor();
        if (mapColor != null && mapColor != MapColor.NONE) {
            int col = mapColor.col & 0xFFFFFF;
            if (col != 0) return col;
        }
        return 0x8E9AAA;
    }

    private static int maxBlocksFor(RelicManager.BuildShape shape) {
        int configured = shape == RelicManager.BuildShape.FILL
                ? RelicboundMod.CONFIG.builderMaxFillBlocks
                : RelicboundMod.CONFIG.builderMaxBlocks;
        return Math.max(1, configured);
    }

    /**
     * Derives live Fill dimensions from the two selected corners (A/B), then
     * clamps the box cleanly to {@code maxBlocks}. Never uses a fixed dummy box.
     */
    static int[] fillDimensions(BlockPos a, BlockPos b, int maxBlocks) {
        int max = Math.max(1, maxBlocks);
        if (a == null || b == null) return new int[]{1, 1, 1};
        long rawX = Math.abs((long) a.getX() - b.getX()) + 1L;
        long rawY = Math.abs((long) a.getY() - b.getY()) + 1L;
        long rawZ = Math.abs((long) a.getZ() - b.getZ()) + 1L;
        int dx = (int) Math.min(rawX, max);
        int dy = (int) Math.min(rawY, max);
        int dz = (int) Math.min(rawZ, max);
        return clampDimsToVolume(dx, dy, dz, max);
    }

    /** Reduces dimensions (balanced) until their product fits within maxBlocks. */
    static int[] clampDimsToVolume(int dx, int dy, int dz, int maxBlocks) {
        int max = Math.max(1, maxBlocks);
        dx = Math.max(1, Math.min(dx, max));
        dy = Math.max(1, Math.min(dy, max));
        dz = Math.max(1, Math.min(dz, max));
        long volume = (long) dx * dy * dz;
        if (volume > (long) max * 64L) {
            double scale = Math.cbrt((double) max / (double) volume);
            dx = Math.max(1, (int) Math.round(dx * scale));
            dy = Math.max(1, (int) Math.round(dy * scale));
            dz = Math.max(1, (int) Math.round(dz * scale));
            dx = Math.min(dx, max);
            dy = Math.min(dy, max);
            dz = Math.min(dz, max);
        }
        while ((long) dx * dy * dz > max) {
            if (dx >= dy && dx >= dz) {
                long other = (long) dy * dz;
                int next = (int) Math.max(1L, max / Math.max(1L, other));
                int floor = Math.max(1, Math.max(dy, dz));
                if (next < floor) next = Math.min(dx - 1, floor);
                dx = Math.max(1, Math.min(dx - 1, next));
            } else if (dy >= dz) {
                long other = (long) dx * dz;
                int next = (int) Math.max(1L, max / Math.max(1L, other));
                int floor = Math.max(1, Math.max(dx, dz));
                if (next < floor) next = Math.min(dy - 1, floor);
                dy = Math.max(1, Math.min(dy - 1, next));
            } else {
                long other = (long) dx * dy;
                int next = (int) Math.max(1L, max / Math.max(1L, other));
                int floor = Math.max(1, Math.max(dx, dy));
                if (next < floor) next = Math.min(dz - 1, floor);
                dz = Math.max(1, Math.min(dz - 1, next));
            }
        }
        return new int[]{dx, dy, dz};
    }

    private static int[] fillDimsFromState(ArchitectSyncPayload s) {
        if (s == null) return new int[]{1, 1, 1};
        BlockPos a = ArchitectClientState.parsePos(s.fillA());
        BlockPos b = ArchitectClientState.parsePos(s.fillB());
        return fillDimensions(a, b, RelicboundMod.CONFIG.builderMaxFillBlocks);
    }

    private static int[] shapeDims(int shapeOrdinal, int size, int[] fillDims) {
        RelicManager.BuildShape[] all = RelicManager.BuildShape.values();
        RelicManager.BuildShape shape = shapeOrdinal >= 0 && shapeOrdinal < all.length
                ? all[shapeOrdinal] : RelicManager.BuildShape.PLANE;
        int n = Math.max(1, size);
        int dx;
        int dy;
        int dz;
        switch (shape) {
            case PLANE -> {
                dx = n;
                dy = 1;
                dz = n;
            }
            case WALL -> {
                dx = n;
                dy = n;
                dz = 1;
            }
            case LINE -> {
                dx = n;
                dy = 1;
                dz = 1;
            }
            case PILLAR -> {
                dx = 1;
                dy = n;
                dz = 1;
            }
            case CUBE -> {
                dx = n;
                dy = n;
                dz = n;
            }
            case FILL -> {
                if (fillDims != null && fillDims.length >= 3) {
                    dx = fillDims[0];
                    dy = fillDims[1];
                    dz = fillDims[2];
                } else {
                    dx = 1;
                    dy = 1;
                    dz = 1;
                }
            }
            default -> {
                dx = n;
                dy = 1;
                dz = n;
            }
        }
        return clampDimsToVolume(dx, dy, dz, maxBlocksFor(shape));
    }

    private static int neededBlocks(int shapeOrdinal, int size, int modeOrdinal, int[] fillDims) {
        if (modeOrdinal == RelicManager.BuildMode.ERASE.ordinal()) return 0;
        int[] dims = shapeDims(shapeOrdinal, size, fillDims);
        long total = (long) dims[0] * dims[1] * dims[2];
        RelicManager.BuildShape[] allShapes = RelicManager.BuildShape.values();
        RelicManager.BuildShape shape = shapeOrdinal >= 0 && shapeOrdinal < allShapes.length
                ? allShapes[shapeOrdinal] : RelicManager.BuildShape.PLANE;
        int max = maxBlocksFor(shape);
        return (int) Math.min(total, max);
    }

    private static int shadeRgb(int rgb, float factor) {
        int r = Math.min(255, Math.max(0, Math.round(((rgb >> 16) & 0xFF) * factor)));
        int gr = Math.min(255, Math.max(0, Math.round(((rgb >> 8) & 0xFF) * factor)));
        int b = Math.min(255, Math.max(0, Math.round((rgb & 0xFF) * factor)));
        return (r << 16) | (gr << 8) | b;
    }

    private static int blendRgb(int a, int b, float t) {
        int ar = (a >> 16) & 0xFF;
        int ag = (a >> 8) & 0xFF;
        int ab = a & 0xFF;
        int br = (b >> 16) & 0xFF;
        int bg = (b >> 8) & 0xFF;
        int bb = b & 0xFF;
        int r = Math.round(ar + (br - ar) * t);
        int gr = Math.round(ag + (bg - ag) * t);
        int bl = Math.round(ab + (bb - ab) * t);
        return (r << 16) | (gr << 8) | bl;
    }

    private static void drawCorner(GuiGraphicsExtractor g, int x, int y, int dx, int dy,
                                   int len, int color) {
        int x2 = x + dx * len;
        int y2 = y + dy * len;
        g.fill(Math.min(x, x2), Math.min(y, y + 1), Math.max(x, x2), Math.max(y, y + 1), color);
        g.fill(Math.min(x, x + 1), Math.min(y, y2), Math.max(x, x + 1), Math.max(y, y2), color);
    }

    private static int hitRect(int[][] rects, int mx, int my) {
        for (int i = 0; i < rects.length; i++) {
            int[] r = rects[i];
            if (r[2] <= 0 || r[3] <= 0) continue;
            if (mx >= r[0] && mx < r[0] + r[2] && my >= r[1] && my < r[1] + r[3]) return i;
        }
        return -1;
    }

    private static boolean in(int px, int py, int x, int y, int w, int h) {
        return px >= x && px < x + w && py >= y && py < y + h;
    }

    private static int clampOrdinal(int ordinal, int length) {
        if (length <= 0) return 0;
        return Math.max(0, Math.min(length - 1, ordinal));
    }

    /** Clamp that never throws/produces an inverted range when max &lt; min. */
    private static int clampCoord(int value, int min, int max) {
        if (max <= min) return min;
        return Math.max(min, Math.min(max, value));
    }

    // ------------------------------------------------------------------
    // Input
    // ------------------------------------------------------------------

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean isDoubleClick) {
        if (event.button() == 0) {
            int mx = (int) event.x();
            int my = (int) event.y();

            if (in(mx, my, closeX, closeY, closeW, closeH)) {
                playClick();
                onClose();
                return true;
            }

            if (in(mx, my, viewportX, viewportY, viewportW, viewportH)) {
                draggingPreview = true;
                lastPreviewNanos = System.nanoTime();
                return true;
            }

            int shapeHit = hitRect(shapeRects, mx, my);
            if (shapeHit >= 0) {
                RelicManager.BuildShape[] shapes = RelicManager.BuildShape.values();
                if (shapeHit < shapes.length) {
                    playClick();
                    send("shape:" + shapes[shapeHit].name());
                    return true;
                }
            }

            int sizeHit = hitRect(sizeRects, mx, my);
            if (sizeHit >= 0) {
                playClick();
                send("size:" + SIZES[sizeHit]);
                return true;
            }

            int modeHit = hitRect(modeRects, mx, my);
            if (modeHit >= 0) {
                RelicManager.BuildMode[] modes = RelicManager.BuildMode.values();
                if (modeHit < modes.length) {
                    playClick();
                    send("mode:" + modes[modeHit].name());
                    return true;
                }
            }

            int actionHit = hitRect(actionRects, mx, my);
            if (actionHit >= 0 && actionHit < ACTION_IDS.length) {
                String action = ACTION_IDS[actionHit];
                playClick();
                if ("close".equals(action)) {
                    onClose();
                } else {
                    send(action);
                }
                return true;
            }
        }
        return super.mouseClicked(event, isDoubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (draggingPreview) {
            previewYaw += (float) dragX * 0.012f;
            if (previewYaw > (float) (Math.PI * 2.0)) previewYaw -= (float) (Math.PI * 2.0);
            if (previewYaw < -(float) (Math.PI * 2.0)) previewYaw += (float) (Math.PI * 2.0);
            previewPitch = Math.max(0.25f, Math.min(1.10f, previewPitch + (float) dragY * 0.010f));
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (draggingPreview && event.button() == 0) {
            draggingPreview = false;
            return true;
        }
        return super.mouseReleased(event);
    }

    // ------------------------------------------------------------------
    // Text helpers
    // ------------------------------------------------------------------

    private String trim(String text, int maxWidth) {
        if (text == null) return "";
        if (maxWidth <= 0) return "";
        if (font.width(text) <= maxWidth) return text;
        return font.plainSubstrByWidth(text, Math.max(0, maxWidth - font.width("..."))) + "...";
    }

    private static String shapeLabel(int ordinal) {
        RelicManager.BuildShape[] values = RelicManager.BuildShape.values();
        return ordinal >= 0 && ordinal < values.length ? values[ordinal].label : "Plane";
    }

    private static String modeLabel(int ordinal) {
        RelicManager.BuildMode[] values = RelicManager.BuildMode.values();
        return ordinal >= 0 && ordinal < values.length ? values[ordinal].label : "Place";
    }

    private static String fmt(BlockPos p) {
        return "(" + p.getX() + ", " + p.getY() + ", " + p.getZ() + ")";
    }
}
