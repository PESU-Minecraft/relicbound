package com.relicbound.client;

import com.relicbound.relic.RelicType;
import com.relicbound.relic.RelicboundItems;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * Relicbound Relic Codex — a custom-drawn dark-obsidian & gold RPG reference.
 *
 * <p>Shows every relic with its real 16x16 item icon, a Base / Mythic 1-of-1
 * toggle for the four real Mythic relics, structured Passive / Active / Key
 * Details cards, plus server Rules &amp; Controls and Leaderboard pages.</p>
 */
public class RelicGuideScreen extends Screen {
    private static final int PANEL_MAX_W = 420;
    private static final int PANEL_MAX_H = 252;
    private static final int HEADER_H = 24;
    private static final int FOOTER_H = 22;
    private static final int SIDEBAR_W = 136;
    private static final int PAD = 7;
    private static final int BANNER_H = 56;
    private static final int CARD_GAP = 4;

    private static final int GOLD = 0xFFC89B3C;
    private static final int GOLD_LIGHT = 0xFFFFD786;
    private static final int INNER_BEVEL = 0xFF232C42;

    private final List<String> leaderboardLines;
    private final List<SidebarRow> sidebarRows;

    private RelicType selectedRelic;
    private boolean viewMythic;
    private boolean showingRules;
    private boolean showingLeaderboard;

    private double sidebarScroll;
    private double rightScroll;
    private int maxSidebarScroll;
    private int maxRightScroll;

    private final long openedAtMs = System.currentTimeMillis();

    private int panelX, panelY, panelW, panelH;
    private int bodyTop, footerY;
    private int sideX, sideY, sideW, sideH;
    private int rightX, rightY, rightW, rightH;
    private int closeX, closeY, closeW, closeH;

    private boolean hasToggle;
    private int toggleBaseX, toggleBaseY, toggleBaseW, toggleBaseH;
    private int toggleMythX, toggleMythY, toggleMythW, toggleMythH;

    private final List<SidebarHit> sidebarHits = new ArrayList<>();
    private final List<ButtonHit> buttonHits = new ArrayList<>();

    private static final class SidebarRow {
        final boolean header;
        final String label;
        final RelicType relic;
        final String serverKey;
        final ItemStack icon;

        SidebarRow(String label) {
            this.header = true;
            this.label = label;
            this.relic = null;
            this.serverKey = null;
            this.icon = ItemStack.EMPTY;
        }

        SidebarRow(RelicType relic) {
            this.header = false;
            this.label = relic.displayName;
            this.relic = relic;
            this.serverKey = null;
            this.icon = new ItemStack(relic.getItem());
        }

        SidebarRow(String serverKey, String label, ItemStack icon) {
            this.header = false;
            this.label = label;
            this.relic = null;
            this.serverKey = serverKey;
            this.icon = icon;
        }
    }

    private static final class SidebarHit {
        final int x, y, w, h;
        final RelicType relic;
        final String serverKey;

        SidebarHit(int x, int y, int w, int h, RelicType relic, String serverKey) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.relic = relic;
            this.serverKey = serverKey;
        }
    }

    private static final class CardData {
        final String header;
        final String badge;
        final int accent;
        final List<String> lines;

        CardData(String header, String badge, int accent, List<String> lines) {
            this.header = header;
            this.badge = badge;
            this.accent = accent;
            this.lines = lines == null ? List.of() : lines;
        }
    }

    private static final class ButtonHit {
        final int x, y, w, h;
        final String command;

        ButtonHit(int x, int y, int w, int h, String command) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.command = command;
        }
    }

    public RelicGuideScreen(String initialRelicId, boolean initialMythic, List<String> leaderboardLines) {
        super(Component.literal("Relic Codex"));
        List<String> lines = new ArrayList<>();
        if (leaderboardLines != null) {
            for (String line : leaderboardLines) {
                if (lines.size() >= 64) break;
                lines.add(line == null ? "" : line);
            }
        }
        this.leaderboardLines = lines;
        this.sidebarRows = buildSidebarRows();

        RelicType parsed = RelicType.byId(initialRelicId);
        if (parsed != null) {
            this.selectedRelic = parsed;
            this.viewMythic = initialMythic && parsed.hasRealMythic();
        } else {
            this.selectedRelic = RelicType.STORMCALLER_AXE;
            this.viewMythic = false;
        }
    }

    private static List<SidebarRow> buildSidebarRows() {
        List<SidebarRow> rows = new ArrayList<>();
        rows.add(new SidebarRow("COMBAT (7)"));
        for (RelicType rt : RelicType.values()) {
            if (rt.isCombat) rows.add(new SidebarRow(rt));
        }
        rows.add(new SidebarRow("UTILITY & TOOL (3)"));
        rows.add(new SidebarRow(RelicType.FORGEHEART));
        rows.add(new SidebarRow(RelicType.ZEPHYR_BOOTS));
        rows.add(new SidebarRow(RelicType.ARCHITECT_SCEPTER));
        rows.add(new SidebarRow("SERVER"));
        rows.add(new SidebarRow("rules", "Rules & Controls", new ItemStack(Items.BOOK)));
        rows.add(new SidebarRow("leaderboard", "Leaderboard", new ItemStack(Items.GOLD_INGOT)));
        return rows;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean isInGameUi() {
        return true;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        g.fill(0, 0, width, height, 0x74070910);
        // Screen.extractBackground normally drains deferred accessibility
        // subtitles after painting the background; preserve that contract.
        if (minecraft != null && minecraft.gui != null && minecraft.gui.hud != null) {
            minecraft.gui.hud.extractDeferredSubtitles();
        }
    }

    @Override
    protected void init() {
        layout();
    }

    private void layout() {
        int marginX = width < 320 ? 8 : 16;
        int marginY = height < 200 ? 8 : 16;
        int availW = Math.max(1, width - marginX);
        int availH = Math.max(1, height - marginY);
        panelW = Math.max(1, Math.min(PANEL_MAX_W, availW));
        panelH = Math.max(1, Math.min(PANEL_MAX_H, availH));
        panelX = (width - panelW) / 2;
        panelY = (height - panelH) / 2;

        bodyTop = panelY + HEADER_H;
        footerY = panelY + panelH - FOOTER_H;

        sideX = panelX + PAD;
        sideY = bodyTop + 4;
        int interiorW = Math.max(0, panelW - PAD * 2);
        int desiredSide = Math.min(SIDEBAR_W, Math.max(Math.min(60, interiorW), interiorW / 3));
        sideW = Math.max(0, Math.min(desiredSide, Math.max(0, interiorW - 47)));
        int rightStart = sideX + sideW + 7;
        int rightAvailable = Math.max(0, panelX + panelW - PAD - rightStart);
        if (rightAvailable < 40) {
            int desiredSideForRight = Math.max(0, interiorW - 7 - 40);
            sideW = Math.max(0, Math.min(sideW, desiredSideForRight));
            rightStart = sideX + sideW + 7;
        }
        rightX = rightStart;
        rightY = bodyTop + 4;
        rightW = Math.max(0, panelX + panelW - PAD - rightX);
        sideH = Math.max(0, footerY - sideY - 4);
        rightH = Math.max(0, footerY - rightY - 4);

        closeW = 14;
        closeH = 14;
        closeX = panelX + panelW - PAD - closeW;
        closeY = panelY + 5;
    }

    // ------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        float fade = Math.min(1.0f, Math.max(0.0f, (System.currentTimeMillis() - openedAtMs) / 140.0f));
        sidebarHits.clear();
        buttonHits.clear();
        hasToggle = false;

        drawPanel(g, fade);
        drawHeader(g, mouseX, mouseY, fade);
        drawSidebar(g, mouseX, mouseY, fade);
        drawRight(g, mouseX, mouseY, fade);
        drawFooter(g, mouseX, mouseY, fade);

        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    private void drawPanel(GuiGraphicsExtractor g, float fade) {
        g.fill(panelX + 5, panelY + 7, panelX + panelW + 5, panelY + panelH + 7, alpha(0x44000000, fade));
        g.fill(panelX + 2, panelY + 3, panelX + panelW + 2, panelY + panelH + 3, alpha(0x33000000, fade));

        g.fillGradient(panelX, panelY, panelX + panelW, panelY + panelH,
                alpha(0xF20D1018, fade), alpha(0xF2131928, fade));

        // Glowing top rule + gold frame.
        g.fillGradient(panelX + 10, panelY + 1, panelX + panelW - 10, panelY + 2,
                alpha(0x88FFE6A8, fade), alpha(0x33C89B3C, fade));
        g.outline(panelX, panelY, panelW, panelH, alpha(GOLD, fade));
        g.outline(panelX + 1, panelY + 1, panelW - 2, panelH - 2, alpha(INNER_BEVEL, fade));

        corner(g, panelX, panelY, 1, 1, fade);
        corner(g, panelX + panelW, panelY, -1, 1, fade);
        corner(g, panelX, panelY + panelH, 1, -1, fade);
        corner(g, panelX + panelW, panelY + panelH, -1, -1, fade);

        g.fill(panelX + 8, panelY + HEADER_H - 1, panelX + panelW - 8, panelY + HEADER_H,
                alpha(0x66232C42, fade));
        g.fill(panelX + 8, footerY, panelX + panelW - 8, footerY + 1,
                alpha(0x66232C42, fade));
        g.fill(panelX + PAD + sideW + 3, sideY, panelX + PAD + sideW + 4, sideY + sideH,
                alpha(0x44232C42, fade));
    }

    private void corner(GuiGraphicsExtractor g, int x, int y, int dx, int dy, float fade) {
        int c = alpha(GOLD, fade);
        int hx2 = x + dx * 12;
        int hy2 = y + dy * 2;
        g.fill(Math.min(x, hx2), Math.min(y, hy2), Math.max(x, hx2), Math.max(y, hy2), c);
        int vx2 = x + dx * 2;
        int vy2 = y + dy * 12;
        g.fill(Math.min(x, vx2), Math.min(y, vy2), Math.max(x, vx2), Math.max(y, vy2), c);
    }

    private void drawHeader(GuiGraphicsExtractor g, int mouseX, int mouseY, float fade) {
        g.item(new ItemStack(RelicType.STORMCALLER_AXE.getItem()), panelX + PAD, panelY + 4);
        String title = "RELICBOUND CODEX";
        String subtitle = "Relic Guide";
        int titleX = panelX + PAD + 20;
        int maxTitleW = Math.max(0, closeX - 6 - titleX);
        int subW = font.width(subtitle);
        int titleMaxWithSub = Math.max(0, maxTitleW - subW - 6);
        String drawTitle = trim(title, titleMaxWithSub);
        g.text(font, drawTitle, titleX, panelY + 8, alpha(GOLD_LIGHT, fade), true);
        int subX = titleX + font.width(drawTitle) + 6;
        if (subX + 4 < closeX - 4) {
            g.text(font, trim(subtitle, Math.max(0, closeX - 4 - subX)), subX, panelY + 8,
                    alpha(0xFF7E8AA3, fade), false);
        }

        boolean hover = in(mouseX, mouseY, closeX, closeY, closeW, closeH);
        g.fill(closeX, closeY, closeX + closeW, closeY + closeH,
                alpha(hover ? 0xFF5A1F2A : 0x2A101826, fade));
        g.outline(closeX, closeY, closeW, closeH, alpha(hover ? 0xFFFF6B7F : GOLD, fade));
        g.centeredText(font, "\u2715", closeX + closeW / 2, closeY + 3,
                alpha(hover ? 0xFFFF9AA8 : 0xFFC89B3C, fade));
    }

    private int sidebarContentHeight() {
        int total = 2;
        for (SidebarRow row : sidebarRows) {
            total += row.header ? 13 : 17;
        }
        return total;
    }

    private void drawSidebar(GuiGraphicsExtractor g, int mouseX, int mouseY, float fade) {
        int total = sidebarContentHeight();
        if (sideW <= 0 || sideH <= 0) {
            maxSidebarScroll = 0;
            sidebarScroll = 0.0;
            return;
        }
        maxSidebarScroll = Math.max(0, total - sideH);
        sidebarScroll = Math.max(0.0, Math.min(maxSidebarScroll, sidebarScroll));

        g.enableScissor(sideX, sideY, sideX + sideW, sideY + sideH);
        try {
            int y = sideY + 1 - (int) Math.round(sidebarScroll);
            for (SidebarRow row : sidebarRows) {
                if (row.header) {
                    if (y + 13 >= sideY && y <= sideY + sideH) {
                        g.text(font, row.label, sideX + 5, y + 3, alpha(0xFF7E8AA3, fade), true);
                        g.fill(sideX + 5, y + 11, sideX + sideW - 4, y + 12,
                                alpha(0x33232C42, fade));
                    }
                    y += 13;
                    continue;
                }

                int rowH = 15;
                if (y + rowH >= sideY && y <= sideY + sideH) {
                    boolean active;
                    if (row.serverKey != null) {
                        active = row.serverKey.equals("rules") ? showingRules
                                : (row.serverKey.equals("leaderboard") && showingLeaderboard);
                    } else {
                        active = !showingRules && !showingLeaderboard && selectedRelic == row.relic;
                    }
                    boolean hover = in(mouseX, mouseY, sideX, y, sideW, rowH)
                            && in(mouseX, mouseY, sideX, sideY, sideW, sideH);

                    if (active || hover) {
                        g.fill(sideX, y, sideX + sideW, y + rowH,
                                alpha(active ? 0xFF1B2438 : 0x661A2232, fade));
                    }
                    if (active) {
                        g.fill(sideX, y, sideX + 3, y + rowH, alpha(0xFFFFC24A, fade));
                        g.fill(sideX + 3, y, sideX + 4, y + rowH, alpha(0x66FFD786, fade));
                    }

                    int iconY = y + (rowH - 16) / 2;
                    g.item(row.icon, sideX + 6, iconY);
                    int nameColor = active ? 0xFFF3E3BD : (hover ? 0xFFE6ECF8 : 0xFF9AA6BE);
                    int maxNameW = Math.max(20, sideW - 27 - 7);
                    g.text(font, trim(row.label, maxNameW), sideX + 25, y + (rowH - 8) / 2,
                            alpha(nameColor, fade), active);

                    if (row.relic != null && row.relic.hasRealMythic()) {
                        int dotX = sideX + sideW - 7;
                        int dotY = y + rowH / 2 - 2;
                        g.fill(dotX, dotY, dotX + 3, dotY + 3,
                                alpha(active ? 0xFFFFD786 : 0xFFC89B3C, fade));
                    }
                    sidebarHits.add(new SidebarHit(sideX, y, sideW, rowH, row.relic, row.serverKey));
                }
                y += 17;
            }
        } finally {
            g.disableScissor();
        }

        if (maxSidebarScroll > 0 && sideH > 0) {
            int trackX = sideX + sideW - 2;
            int thumbH = Math.max(14, (int) (sideH * (sideH / (double) total)));
            int range = Math.max(1, sideH - thumbH);
            int thumbY = sideY + (int) Math.round(range * (sidebarScroll / maxSidebarScroll));
            g.fill(trackX, sideY, trackX + 2, sideY + sideH, alpha(0x55223048, fade));
            g.fill(trackX - 1, thumbY, trackX + 3, thumbY + thumbH, alpha(GOLD, fade));
        }
    }

    private void drawRight(GuiGraphicsExtractor g, int mouseX, int mouseY, float fade) {
        if (rightW <= 0 || rightH <= 0) return;
        if (showingRules || showingLeaderboard) {
            String title = showingRules ? "RULES & CONTROLS" : "LEADERBOARD";
            g.text(font, title, rightX + 2, rightY + 1, alpha(GOLD_LIGHT, fade), true);
            g.fill(rightX + 2, rightY + 11, rightX + rightW - 4, rightY + 12,
                    alpha(0x66C89B3C, fade));
            List<CardData> cards = showingRules ? buildRulesCards() : buildLeaderboardCards();
            drawScrollableCards(g, cards, rightX, rightY + 16, rightW,
                    Math.max(0, rightH - 16), mouseX, mouseY, fade);
            return;
        }

        RelicType rt = selectedRelic;
        if (rt == null) return;
        boolean mythic = viewMythic && rt.hasRealMythic();
        drawBanner(g, rt, mythic, rightX, rightY, rightW, BANNER_H, mouseX, mouseY, fade);
        int cardsY = rightY + BANNER_H + CARD_GAP;
        drawScrollableCards(g, relicCards(rt, mythic), rightX, cardsY,
                rightW, Math.max(0, rightY + rightH - cardsY), mouseX, mouseY, fade);
    }

    private void drawBanner(GuiGraphicsExtractor g, RelicType rt, boolean mythic,
                            int x, int y, int w, int h, int mouseX, int mouseY, float fade) {
        int accent = mythic ? 0xFFFFD786 : rt.argbColor();
        g.fillGradient(x, y, x + w, y + h, alpha(0xE61B2336, fade), alpha(0xE6111624, fade));
        g.outline(x, y, w, h, alpha(accent, fade));
        g.fill(x, y, x + 3, y + h, alpha(accent, fade));

        int box = 36;
        int ix = x + 7;
        int iy = y + Math.max(2, (h - box) / 2);
        g.fill(ix, iy, ix + box, iy + box, alpha(0xCC0A0F18, fade));
        g.outline(ix, iy, box, box, alpha(accent, fade));
        g.item(displayStack(rt, mythic), ix + (box - 16) / 2, iy + (box - 16) / 2);

        hasToggle = false;
        if (rt.hasRealMythic()) {
            String baseLabel = "Base";
            String mythLabel = "Mythic 1-of-1";
            int baseW = font.width(baseLabel) + 10;
            int mythW = font.width(mythLabel) + 10;
            int toggleW = baseW + mythW + 2;
            int tx = Math.max(x + 4, x + w - toggleW - 6);
            if (tx + toggleW <= x + w - 4) {
                int ty = y + 5;
                int th = 12;
                toggleBaseX = tx;
                toggleBaseY = ty;
                toggleBaseW = baseW;
                toggleBaseH = th;
                toggleMythX = tx + baseW + 2;
                toggleMythY = ty;
                toggleMythW = mythW;
                toggleMythH = th;
                hasToggle = true;

                boolean baseHover = in(mouseX, mouseY, toggleBaseX, toggleBaseY, toggleBaseW, toggleBaseH);
                boolean mythHover = in(mouseX, mouseY, toggleMythX, toggleMythY, toggleMythW, toggleMythH);
                drawToggleSegment(g, toggleBaseX, toggleBaseY, toggleBaseW, toggleBaseH,
                        baseLabel, !mythic, baseHover, fade, false);
                drawToggleSegment(g, toggleMythX, toggleMythY, toggleMythW, toggleMythH,
                        mythLabel, mythic, mythHover, fade, true);
            }
        }

        int titleX = Math.min(x + 49, x + Math.max(0, w - 4));
        int maxTitleW = Math.max(0, x + w - 6 - titleX);
        int titleColor = mythic ? 0xFFFFD786 : lighten(rt.argbColor(), 0.25f);
        g.text(font, trim(rt.displayName, maxTitleW), titleX, y + 18,
                alpha(titleColor, fade), true);
        g.text(font, trim(rt.flavor, maxTitleW), titleX, y + 30,
                alpha(0xFF9AA6BE, fade), false);

        String role = rolePill(rt);
        int rw = Math.min(maxTitleW, font.width(role) + 10);
        int ry = y + 41;
        g.fill(titleX, ry, titleX + rw, ry + 11, alpha(0x662A2113, fade));
        g.outline(titleX, ry, rw, 11, alpha(accent, fade));
        g.text(font, trim(role, Math.max(4, rw - 6)), titleX + 4, ry + 2,
                alpha(0xFFE8C565, fade), false);
    }

    private void drawToggleSegment(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                   String label, boolean active, boolean hover, float fade,
                                   boolean mythicSide) {
        int fill = active ? (mythicSide ? 0xFF4A2A3A : 0xFF3A2E16) : 0xCC101622;
        int edge = active ? 0xFFFFD786 : (hover ? 0xFF8A96AE : 0xFF2C3750);
        int text = active ? (mythicSide ? 0xFFFFD6F2 : 0xFFFFE08A)
                : (hover ? 0xFFE6ECF8 : 0xFF8A96AE);
        g.fill(x, y, x + w, y + h, alpha(fill, fade));
        if (hover && !active) {
            g.fill(x + 1, y + 1, x + w - 1, y + h - 1, alpha(0x22FFD786, fade));
        }
        g.outline(x, y, w, h, alpha(edge, fade));
        g.centeredText(font, label, x + w / 2, y + 2, alpha(text, fade));
    }

    private List<CardData> relicCards(RelicType rt, boolean mythic) {
        List<CardData> cards = new ArrayList<>();
        cards.add(new CardData("\u25B8 PASSIVE", null, 0xFF6FC7C0,
                List.of(rt.passiveSummary(mythic))));

        int cd = rt.ability2CooldownSec(mythic);
        String badge = "CD: " + (cd > 0 ? cd + "s" : "\u2014");
        cards.add(new CardData("\u25B8 ACTIVE [R]", badge, 0xFFE8C565,
                List.of(rt.activeSummary(mythic))));

        List<String> details = new ArrayList<>(rt.shiftDetails(mythic));
        if (!details.isEmpty()) details.add("");
        details.add("Unlock: " + rt.unlockSummary());
        cards.add(new CardData("\u25B8 KEY DETAILS & UNLOCK", null, 0xFFC9973C, details));
        return cards;
    }

    private static List<CardData> buildRulesCards() {
        List<CardData> cards = new ArrayList<>();
        cards.add(new CardData("\u25B8 CONTROLS", null, 0xFF6FC7C0, List.of(
                "[R] Relic ability (or boots/mode)",
                "[Shift+R] Utility boots/mode",
                "[J] Quest Book",
                "[M] Map & Claims",
                "[V] Voice"
        )));
        cards.add(new CardData("\u25B8 LOADOUT", null, 0xFFE8C565, List.of(
                "1 Combat Relic + 1 Utility Relic max.",
                "Architect's Scepter is a free tool slot and does not count toward the loadout limit.",
                "No Ender Chests. Mythic relics are 1-of-1, stealable in PvP, and reclaimable after 10 days unseen (carry it or open its chest to keep it active)."
        )));
        cards.add(new CardData("\u25B8 WORLD & EVENTS", null, 0xFFC9973C, List.of(
                "Boss Raids: the top-DPS MVP claims the primary loot and Mythic rewards.",
                "KOTH: shared hill meter (allies relay, contested pauses, empty 5s grace then 50% decay).",
                "Relic grace: 72h grace applies to crafting and Relic Token redemption."
        )));
        cards.add(new CardData("\u25B8 CODEX", null, 0xFFC9973C, List.of(
                "Select any relic on the left to inspect its passive, active, cooldown and exact mechanics.",
                "The four real 1-of-1 Mythics show a Base | Mythic 1-of-1 toggle in the header banner.",
                "Scroll with the mouse wheel to read every card. Press ESC or \u2715 to close."
        )));
        return cards;
    }

    private List<CardData> buildLeaderboardCards() {
        List<CardData> cards = new ArrayList<>();
        if (leaderboardLines.isEmpty()) {
            cards.add(new CardData(null, null, 0xFF7E8AA3,
                    List.of("No leaderboard data yet.")));
            return cards;
        }
        for (String line : leaderboardLines) {
            if (line == null || line.isBlank()) {
                cards.add(new CardData(null, null, 0x44232C42, List.of("")));
            } else {
                boolean heading = line.startsWith("=") || line.startsWith("--")
                        || line.startsWith("[") || (line.length() == line.trim().length()
                        && line.equals(line.toUpperCase(java.util.Locale.ROOT)));
                cards.add(new CardData(heading ? line : null, null,
                        heading ? 0xFFE8C565 : 0xFFC9973C,
                        heading ? List.of() : List.of(line)));
            }
        }
        return cards;
    }

    private int measureCards(List<CardData> cards, int cardW) {
        int total = 0;
        for (CardData card : cards) {
            total += measureCard(card, cardW) + CARD_GAP;
        }
        if (!cards.isEmpty()) total -= CARD_GAP;
        return total;
    }

    private int measureCard(CardData card, int cardW) {
        int textW = Math.max(12, cardW - 13);
        int h = 5;
        if (card.header != null) h += 11;
        for (String line : card.lines) {
            if (line == null || line.isEmpty()) {
                h += 4;
            } else {
                h += wrap(line, textW).size() * 9;
            }
        }
        return h + 5;
    }

    private void drawScrollableCards(GuiGraphicsExtractor g, List<CardData> cards,
                                     int x, int y, int w, int h,
                                     int mouseX, int mouseY, float fade) {
        if (h <= 0 || w <= 0) {
            maxRightScroll = 0;
            rightScroll = 0;
            return;
        }
        int cardW = Math.max(30, w - 5);
        int total = measureCards(cards, cardW);
        maxRightScroll = Math.max(0, total - h);
        rightScroll = Math.max(0.0, Math.min(maxRightScroll, rightScroll));

        g.enableScissor(x, y, x + w, y + h);
        try {
            int cy = y - (int) Math.round(rightScroll);
            for (CardData card : cards) {
                int ch = measureCard(card, cardW);
                if (cy + ch >= y && cy <= y + h) {
                    drawCard(g, card, x, cy, cardW, ch, fade);
                }
                cy += ch + CARD_GAP;
            }
        } finally {
            g.disableScissor();
        }

        if (maxRightScroll > 0) {
            int trackX = x + w - 2;
            int thumbH = Math.max(14, (int) (h * (h / (double) total)));
            int range = Math.max(1, h - thumbH);
            int thumbY = y + (int) Math.round(range * (rightScroll / maxRightScroll));
            g.fill(trackX, y, trackX + 2, y + h, alpha(0x55223048, fade));
            g.fill(trackX - 1, thumbY, trackX + 3, thumbY + thumbH, alpha(GOLD, fade));
        }
    }

    private void drawCard(GuiGraphicsExtractor g, CardData card, int x, int y, int w, int h, float fade) {
        g.fillGradient(x, y, x + w, y + h, alpha(0xE6121826, fade), alpha(0xE60E131D, fade));
        g.outline(x, y, w, h, alpha(card.accent, fade));
        g.fill(x, y, x + 3, y + h, alpha(card.accent, fade));

        int textX = x + 7;
        int textW = Math.max(12, w - 13);
        int ty = y + 5;

        if (card.header != null) {
            g.text(font, trim(card.header, Math.max(10, textW - (card.badge != null ? font.width(card.badge) + 10 : 0))),
                    textX, ty, alpha(card.accent, fade), true);
            if (card.badge != null) {
                int bw = font.width(card.badge) + 8;
                int bx = x + w - 5 - bw;
                g.fill(bx, ty - 2, bx + bw, ty + 9, alpha(0x663A2E16, fade));
                g.outline(bx, ty - 2, bw, 11, alpha(GOLD, fade));
                g.centeredText(font, card.badge, bx + bw / 2, ty,
                        alpha(GOLD_LIGHT, fade));
            }
            ty += 11;
        }

        for (String line : card.lines) {
            if (line == null || line.isEmpty()) {
                ty += 4;
                continue;
            }
            int color = lineColor(line);
            for (String wrapped : wrap(line, textW)) {
                g.text(font, wrapped, textX, ty, alpha(color, fade), false);
                ty += 9;
            }
        }
    }

    private static int lineColor(String line) {
        if (line.startsWith("Unlock:")) return 0xFFE8C565;
        if (line.startsWith("Passive:")) return 0xFFB9D8D6;
        if (line.startsWith("Active")) return 0xFFF0D79A;
        return 0xFFD9DEEA;
    }

    private void drawFooter(GuiGraphicsExtractor g, int mouseX, int mouseY, float fade) {
        String[] labels = {"\u2726 Test in Void Range", "Quest Book [J]", "Dueling Arena"};
        String[] commands = {"relics test", "quests", "duel"};
        int availW = Math.max(3, panelW - PAD * 2);
        int gap = availW >= 180 ? 5 : 3;
        int bw = Math.max(1, (availW - gap * 2) / 3);
        int by = footerY + 3;
        int bh = Math.max(12, FOOTER_H - 6);

        for (int i = 0; i < labels.length; i++) {
            int bx = panelX + PAD + i * (bw + gap);
            boolean hover = in(mouseX, mouseY, bx, by, bw, bh);
            drawBottomButton(g, bx, by, bw, bh, labels[i], hover, fade, i == 0);
            buttonHits.add(new ButtonHit(bx, by, bw, bh, commands[i]));
        }
    }

    private void drawBottomButton(GuiGraphicsExtractor g, int x, int y, int w, int h,
                                  String label, boolean hover, float fade, boolean primary) {
        int top = primary ? 0xFF3A2E16 : 0xFF1B2438;
        int bottom = primary ? 0xFF241A0C : 0xFF101521;
        int edge = primary ? GOLD : 0xFF4A5A7E;
        int text = primary ? GOLD_LIGHT : 0xFFD9DEEA;
        g.fillGradient(x, y, x + w, y + h, alpha(top, fade), alpha(bottom, fade));
        if (hover) {
            g.fill(x + 1, y + 1, x + w - 1, y + h - 1, alpha(0x2AFFD786, fade));
        }
        g.outline(x, y, w, h, alpha(hover ? GOLD_LIGHT : edge, fade));
        g.centeredText(font, trim(label, Math.max(8, w - 8)), x + w / 2, y + (h - 8) / 2,
                alpha(hover ? 0xFFFFF2CC : text, fade));
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static String rolePill(RelicType rt) {
        if (rt == RelicType.ARCHITECT_SCEPTER) return "Free Tool Slot";
        if (!rt.isCombat) return "Utility";
        return "Two-Handed Combat";
    }

    private static ItemStack displayStack(RelicType rt, boolean mythic) {
        if (mythic) {
            Item mythicItem = switch (rt) {
                case STORMCALLER_AXE -> RelicboundItems.MYTHIC_ARCANITE_REAPER;
                case PHANTOM_BLADE -> RelicboundItems.MYTHIC_PHANTOM_BLADE;
                case BLOODFANG_MACE -> RelicboundItems.MYTHIC_BLACKHAND;
                case SOULREAPER_BOW -> RelicboundItems.MYTHIC_SOULREAPER_BOW;
                default -> null;
            };
            if (mythicItem != null) return new ItemStack(mythicItem);
        }
        return new ItemStack(rt.getItem());
    }

    private static int lighten(int argb, float amount) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int gr = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        r = Math.min(255, Math.round(r + (255 - r) * amount));
        gr = Math.min(255, Math.round(gr + (255 - gr) * amount));
        b = Math.min(255, Math.round(b + (255 - b) * amount));
        return (a << 24) | (r << 16) | (gr << 8) | b;
    }

    private static int alpha(int color, float fade) {
        int a = (color >>> 24) & 0xFF;
        int scaled = Math.max(0, Math.min(255, Math.round(a * fade)));
        return (scaled << 24) | (color & 0x00FFFFFF);
    }

    private static boolean in(int px, int py, int x, int y, int w, int h) {
        return px >= x && px < x + w && py >= y && py < y + h;
    }

    private List<String> wrap(String text, int maxWidth) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty() || maxWidth <= 0) return out;
        String rest = text;
        while (!rest.isEmpty()) {
            if (font.width(rest) <= maxWidth) {
                out.add(rest);
                break;
            }
            int cut = rest.length();
            while (cut > 1 && font.width(rest.substring(0, cut)) > maxWidth) cut--;
            int space = rest.lastIndexOf(' ', cut);
            if (space > 0) cut = space;
            out.add(rest.substring(0, cut).trim());
            rest = rest.substring(cut).trim();
        }
        return out;
    }

    private String trim(String text, int maxWidth) {
        if (text == null) return "";
        if (maxWidth <= 0) return "";
        if (font.width(text) <= maxWidth) return text;
        return font.plainSubstrByWidth(text, Math.max(0, maxWidth - font.width("..."))) + "...";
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

            if (in(mx, my, sideX, sideY, sideW, sideH)) {
                for (SidebarHit hit : sidebarHits) {
                    if (in(mx, my, hit.x, hit.y, hit.w, hit.h)) {
                        playClick();
                        if (hit.serverKey != null) {
                            showingRules = "rules".equals(hit.serverKey);
                            showingLeaderboard = "leaderboard".equals(hit.serverKey);
                        } else if (hit.relic != null) {
                            selectedRelic = hit.relic;
                            viewMythic = false;
                            showingRules = false;
                            showingLeaderboard = false;
                        }
                        rightScroll = 0.0;
                        return true;
                    }
                }
            }

            if (hasToggle) {
                RelicType rt = selectedRelic;
                if (rt != null && rt.hasRealMythic() && !showingRules && !showingLeaderboard) {
                    if (in(mx, my, toggleBaseX, toggleBaseY, toggleBaseW, toggleBaseH)) {
                        if (viewMythic) {
                            viewMythic = false;
                            rightScroll = 0.0;
                            playClick();
                        }
                        return true;
                    }
                    if (in(mx, my, toggleMythX, toggleMythY, toggleMythW, toggleMythH)) {
                        if (!viewMythic) {
                            viewMythic = true;
                            rightScroll = 0.0;
                            playClick();
                        }
                        return true;
                    }
                }
            }

            for (ButtonHit hit : buttonHits) {
                if (in(mx, my, hit.x, hit.y, hit.w, hit.h)) {
                    playClick();
                    runCommand(hit.command);
                    return true;
                }
            }
        }
        return super.mouseClicked(event, isDoubleClick);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int mx = (int) mouseX;
        int my = (int) mouseY;
        if (in(mx, my, sideX, sideY, sideW, sideH)) {
            if (maxSidebarScroll > 0) {
                sidebarScroll = Math.max(0.0, Math.min(maxSidebarScroll,
                        sidebarScroll - scrollY * 16.0));
                return true;
            }
        } else if (in(mx, my, rightX, rightY, rightW, rightH)) {
            if (maxRightScroll > 0) {
                rightScroll = Math.max(0.0, Math.min(maxRightScroll,
                        rightScroll - scrollY * 18.0));
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        // Footer advertises "Quest Book [J]": jump to the Quest Book cleanly,
        // but do not swallow modified shortcuts (Ctrl/Alt+J).
        if (event.key() == GLFW.GLFW_KEY_J
                && !event.hasControlDown() && !event.hasAltDown()) {
            runCommand("quests");
            return true;
        }
        return super.keyPressed(event);
    }

    private static void playClick() {
        Minecraft mc = Minecraft.getInstance();
        mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK.value(), 1.0f));
    }

    private void runCommand(String command) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && mc.player.connection != null) {
            mc.player.connection.sendCommand(command);
        }
        onClose();
    }
}
