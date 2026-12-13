package com.relicbound.client;
import com.relicbound.net.ArchitectSyncPayload;
import com.relicbound.net.ArchitectActionPayload;
import com.relicbound.relic.RelicManager;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;

/**
 * Real client GUI for the Architect's Scepter. Shapes are arranged as a
 * radial wheel (the same idea as Effortless Building's ALT menu), with the
 * size / mode / action controls underneath.
 */
public class ArchitectScreen extends Screen {
    private static final int PANEL_MAX_W = 340;
    private static final int PANEL_MAX_H = 232;
    private static final int BTN_H = 16;

    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;
    private int centerX;
    private int radialY;
    private int radius;
    private int lastVersion = -1;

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
        ArchitectSyncPayload s = ArchitectClientState.get();
        lastVersion = ArchitectClientState.version();

        panelW = Math.min(width - 16, PANEL_MAX_W);
        panelH = Math.min(height - 8, PANEL_MAX_H);
        panelX = (width - panelW) / 2;
        panelY = (height - panelH) / 2;
        centerX = panelX + panelW / 2;

        radialY = panelY + 90;
        radius = Math.min(42, Math.max(32, panelW / 8));

        // --- Radial shape wheel -------------------------------------------------
        RelicManager.BuildShape[] shapes = RelicManager.BuildShape.values();
        int shapeW = 54;
        for (int i = 0; i < shapes.length; i++) {
            RelicManager.BuildShape shape = shapes[i];
            double angle = -Math.PI / 2.0 + i * (2.0 * Math.PI / shapes.length);
            int bx = (int) Math.round(centerX + Math.cos(angle) * radius) - shapeW / 2;
            int by = (int) Math.round(radialY + Math.sin(angle) * radius) - BTN_H / 2;
            boolean active = s.shapeOrdinal() == shape.ordinal();
            addRenderableWidget(Button.builder(label(shape.label, active),
                            b -> send("shape:" + shape.name()))
                    .bounds(bx, by, shapeW, BTN_H).build());
        }

        // --- Size ---------------------------------------------------------------
        int[] sizes = {1, 3, 5, 7};
        int sizeW = 42;
        int sizeGap = 4;
        int sizeTotal = sizes.length * sizeW + (sizes.length - 1) * sizeGap;
        int sizeX = centerX - sizeTotal / 2;
        int sizeY = panelY + 146;
        for (int i = 0; i < sizes.length; i++) {
            int size = sizes[i];
            boolean active = s.size() == size;
            addRenderableWidget(Button.builder(label("Size " + size, active),
                            b -> send("size:" + size))
                    .bounds(sizeX + i * (sizeW + sizeGap), sizeY, sizeW, BTN_H).build());
        }

        // --- Mode ---------------------------------------------------------------
        RelicManager.BuildMode[] modes = RelicManager.BuildMode.values();
        int modeW = 58;
        int modeGap = 4;
        int modeTotal = modes.length * modeW + (modes.length - 1) * modeGap;
        int modeX = centerX - modeTotal / 2;
        int modeY = panelY + 166;
        for (int i = 0; i < modes.length; i++) {
            RelicManager.BuildMode mode = modes[i];
            boolean active = s.modeOrdinal() == mode.ordinal();
            addRenderableWidget(Button.builder(label(mode.label, active),
                            b -> send("mode:" + mode.name()))
                    .bounds(modeX + i * (modeW + modeGap), modeY, modeW, BTN_H).build());
        }

        // --- Actions ------------------------------------------------------------
        String[][] actions = {
                {"Undo", "undo"},
                {"Redo", "redo"},
                {"Clear", "clear_fill"},
                {"Preview " + (s.preview() ? "ON" : "OFF"), "preview"},
                {"Mat", "material_clear"},
                {"Close", "close"}
        };
        int actW = 46;
        int actGap = 2;
        int actTotal = actions.length * actW + (actions.length - 1) * actGap;
        int actX = centerX - actTotal / 2;
        int actY = panelY + 186;
        for (int i = 0; i < actions.length; i++) {
            String action = actions[i][1];
            addRenderableWidget(Button.builder(Component.literal(actions[i][0]),
                            b -> {
                                if ("close".equals(action)) {
                                    onClose();
                                } else {
                                    send(action);
                                }
                            })
                    .bounds(actX + i * (actW + actGap), actY, actW, BTN_H).build());
        }
    }

    /** Called when a fresh sync packet arrives while this screen is open. */
    public void onSync() {
        if (ArchitectClientState.version() != lastVersion) {
            rebuildWidgets();
        }
    }

    private void send(String action) {
        ArchitectClientState.set(ArchitectClientState.get()); // bump version so labels refresh
        net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.send(
                new ArchitectActionPayload(action));
        rebuildWidgets();
    }

    private static Component label(String text, boolean active) {
        return Component.literal(active ? "* " + text : text)
                .withStyle(active ? ChatFormatting.AQUA : ChatFormatting.WHITE);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        ArchitectSyncPayload s = ArchitectClientState.get();

        g.fill(panelX, panelY, panelX + panelW, panelY + panelH, 0xDD101018);
        g.fill(panelX, panelY, panelX + panelW, panelY + 2, 0xFF55FFFF);
        g.fill(panelX, panelY + panelH - 2, panelX + panelW, panelY + panelH, 0xFF227788);

        g.centeredText(font, title.copy().withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD),
                centerX, panelY + 6, 0xFF66FFFF);

        String shape = shapeLabel(s.shapeOrdinal());
        String mode = modeLabel(s.modeOrdinal());
        String info = shape + "  |  Size " + s.size() + "  |  " + mode;
        g.centeredText(font, Component.literal(info).withStyle(ChatFormatting.GRAY),
                centerX, panelY + 20, 0xFFCCCCCC);

        String material = materialLabel(s);
        g.centeredText(font, Component.literal(material).withStyle(ChatFormatting.GRAY),
                centerX, panelY + 32, 0xFFAAAAAA);

        // Draw the selected material icon just under the material line.
        ItemStack icon = materialIcon(s.materialId());
        if (!icon.isEmpty()) {
            g.item(icon, panelX + 10, panelY + 44);
        }

        // Fill corner indicator.
        BlockPos a = ArchitectClientState.parsePos(s.fillA());
        BlockPos b = ArchitectClientState.parsePos(s.fillB());
        if (a != null) {
            String fill = b != null
                    ? "Fill: " + fmt(a) + " -> " + fmt(b)
                    : "Corner A " + fmt(a) + " — right-click corner B";
            g.centeredText(font, Component.literal(fill).withStyle(ChatFormatting.AQUA),
                    centerX, panelY + 128, 0xFF66FFFF);
        }

        if (s.status() != null && !s.status().isEmpty()) {
            g.centeredText(font, Component.literal(s.status()).withStyle(ChatFormatting.YELLOW),
                    centerX, panelY + 204, 0xFFFFDD55);
        }

        g.centeredText(font, Component.literal("Right-click block: build  |  Press R: menu  |  Middle-click: pick material")
                        .withStyle(ChatFormatting.DARK_GRAY),
                centerX, panelY + panelH - 12, 0xFF777788);

        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    private static String shapeLabel(int ordinal) {
        RelicManager.BuildShape[] values = RelicManager.BuildShape.values();
        return ordinal >= 0 && ordinal < values.length ? values[ordinal].label : "Plane";
    }

    private static String modeLabel(int ordinal) {
        RelicManager.BuildMode[] values = RelicManager.BuildMode.values();
        return ordinal >= 0 && ordinal < values.length ? values[ordinal].label : "Place";
    }

    private static String materialLabel(ArchitectSyncPayload s) {
        if (s.materialId() == null || s.materialId().isEmpty()) {
            return "Material: offhand / inventory";
        }
        Block block = BuiltInRegistries.BLOCK.getOptional(Identifier.tryParse(s.materialId())).orElse(null);
        String name = block != null ? block.getName().getString() : s.materialId();
        return "Material: " + name + (s.materialCount() < 0 ? "" : " x" + s.materialCount());
    }

    private static ItemStack materialIcon(String id) {
        if (id == null || id.isEmpty()) return ItemStack.EMPTY;
        Identifier identifier = Identifier.tryParse(id);
        if (identifier == null) return ItemStack.EMPTY;
        Block block = BuiltInRegistries.BLOCK.getOptional(identifier).orElse(null);
        return block == null ? ItemStack.EMPTY : new ItemStack(block);
    }

    private static String fmt(BlockPos p) {
        return "(" + p.getX() + ", " + p.getY() + ", " + p.getZ() + ")";
    }
}
