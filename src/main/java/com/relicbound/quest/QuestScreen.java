package com.relicbound.quest;
import com.relicbound.net.QuestSyncPayload;
import com.relicbound.net.QuestActionPayload;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * Relicbound Codex — a custom-drawn RPG quest grimoire.
 *
 * <p>Everything here is painted with {@link GuiGraphicsExtractor}: no vanilla
 * grey buttons, no menu background. The screen is an in-game overlay, so it
 * keeps the world and HUD visible (see {@link #isInGameUi()} and
 * {@link #extractBackground}).
 */
public class QuestScreen extends Screen {
    private static final String[] CHAPTERS = {"Guide", "Ch. I", "Ch. II", "Eyes", "Bosses", "The End", "Daily"};
    private static final String[] CHAPTER_ICONS = {
            "minecraft:book",
            "minecraft:iron_sword",
            "minecraft:diamond_sword",
            "minecraft:ender_eye",
            "minecraft:wither_skeleton_skull",
            "minecraft:end_portal_frame",
            "minecraft:clock"
    };

    private static final int CARD_H = 54;
    private static final int CARD_GAP = 6;
    private static final int HEADER_H = 34;
    private static final int FOOTER_H = 16;
    private static final int SIDEBAR_W = 104;
    private static final int SIDEBAR_LABEL_H = 12;
    private static final int PAD = 10;

    private static final int GOLD = 0xFFC89B3C;
    private static final int GOLD_LIGHT = 0xFFFFD786;
    private static final int INNER_BEVEL = 0xFF232C42;

    private static List<QuestSyncPayload.QuestEntry> cachedEntries = List.of();

    private int activeTab = 0;
    private double scroll = 0.0;
    private final long openedAtMs = System.currentTimeMillis();

    private int panelX, panelY, panelW, panelH;
    private int bodyTop, footerY;
    private int sideX, sideY, sideW, sideH, chapterRowH;
    private int feedX, feedY, feedW, feedH;
    private int closeX, closeY, closeW, closeH;
    private int trackX, trackY, trackH;
    private int scrollThumbY, scrollThumbH;

    private boolean draggingScroll;
    private double dragGrabOffset;

    private final List<ActionHit> actionHits = new ArrayList<>();
    private QuestSyncPayload.QuestEntry hoveredEntry;

    private static final class ActionHit {
        final int x, y, w, h;
        final String action;

        ActionHit(int x, int y, int w, int h, String action) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.action = action;
        }
    }

    public QuestScreen() {
        super(Component.literal("Relicbound Codex"));
    }

    public static void updateEntries(List<QuestSyncPayload.QuestEntry> entries) {
        cachedEntries = entries != null ? entries : List.of();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /**
     * MC 26.2: in-game UI screens must opt in here, otherwise
     * Screen.extractBackground replaces the world + HUD with
     * INWORLD_MENU_BACKGROUND and a full-screen blur.
     */
    @Override
    public boolean isInGameUi() {
        return true;
    }

    /**
     * Deliberately does NOT call extractBlurredBackground/extractMenuBackground:
     * a clean, subtle dim keeps the world and HUD intact while the Codex is
     * open and after it closes.
     */
    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        g.fill(0, 0, width, height, 0x74070910);
    }

    public void onSync() {
        rebuildWidgets();
    }

    @Override
    protected void init() {
        layout();
        draggingScroll = false;
        clampScroll();
    }

    private void layout() {
        panelW = Math.min(width - 28, 468);
        panelH = Math.min(height - 28, 282);
        panelX = (width - panelW) / 2;
        panelY = (height - panelH) / 2;

        bodyTop = panelY + HEADER_H;
        footerY = panelY + panelH - FOOTER_H;

        sideX = panelX + PAD;
        sideY = bodyTop + 6;
        sideW = Math.min(SIDEBAR_W, Math.max(72, panelW / 3));
        sideH = Math.max(0, footerY - sideY - 6);
        chapterRowH = Math.max(17, Math.min(27, (sideH - SIDEBAR_LABEL_H - 4) / CHAPTERS.length));

        feedX = sideX + sideW + 10;
        feedY = bodyTop + 6;
        feedW = Math.max(40, panelX + panelW - PAD - feedX);
        feedH = Math.max(0, footerY - feedY - 6);

        trackX = feedX + feedW - 3;
        trackY = feedY;
        trackH = feedH;

        closeW = 14;
        closeH = 14;
        closeX = panelX + panelW - PAD - closeW;
        closeY = panelY + 9;
    }

    // ------------------------------------------------------------------
    // Data helpers
    // ------------------------------------------------------------------

    private List<QuestSyncPayload.QuestEntry> currentTabEntries() {
        List<QuestSyncPayload.QuestEntry> out = new ArrayList<>();
        for (QuestSyncPayload.QuestEntry e : cachedEntries) {
            if (e.chapter() == activeTab) out.add(e);
        }
        return out;
    }

    private List<QuestSyncPayload.QuestEntry> entriesFor(int chapter) {
        List<QuestSyncPayload.QuestEntry> out = new ArrayList<>();
        for (QuestSyncPayload.QuestEntry e : cachedEntries) {
            if (e.chapter() == chapter) out.add(e);
        }
        return out;
    }

    private double maxScroll() {
        int count = currentTabEntries().size();
        if (count == 0 || feedH <= 0) return 0.0;
        int content = 4 + count * CARD_H + Math.max(0, count - 1) * CARD_GAP;
        return Math.max(0.0, content - feedH);
    }

    private void clampScroll() {
        scroll = Math.max(0.0, Math.min(maxScroll(), scroll));
    }

    private int chapterRowY(int chapter) {
        return sideY + SIDEBAR_LABEL_H + chapter * chapterRowH;
    }

    private int chapterClaimed(int chapter) {
        int claimed = 0;
        for (QuestSyncPayload.QuestEntry e : entriesFor(chapter)) {
            if (!e.infoOnly() && e.target() > 0 && e.claimed()) claimed++;
        }
        return claimed;
    }

    private int chapterTotal(int chapter) {
        int total = 0;
        for (QuestSyncPayload.QuestEntry e : entriesFor(chapter)) {
            if (!e.infoOnly() && e.target() > 0) total++;
        }
        return total;
    }

    private boolean chapterHasReady(int chapter) {
        for (QuestSyncPayload.QuestEntry e : entriesFor(chapter)) {
            if (!e.infoOnly() && !e.claimed() && e.target() > 0 && e.progress() >= e.target()) {
                return true;
            }
        }
        return false;
    }

    private boolean chapterHasUnclaimedHint(int chapter) {
        for (QuestSyncPayload.QuestEntry e : entriesFor(chapter)) {
            if (e.id() != null && e.id().startsWith("unlock_hint:")) return true;
        }
        return false;
    }

    private static ItemStack resolveIcon(String iconId) {
        Identifier id = Identifier.tryParse(iconId == null ? "" : iconId);
        if (id != null) {
            Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(Items.BOOK);
            return new ItemStack(item);
        }
        return new ItemStack(Items.BOOK);
    }

    private static String safe(String text) {
        return text == null ? "" : text;
    }

    // ------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        float fade = Math.min(1.0f, Math.max(0.0f, (System.currentTimeMillis() - openedAtMs) / 140.0f));
        actionHits.clear();
        hoveredEntry = null;
        clampScroll();

        drawPanel(g, fade);
        drawHeader(g, mouseX, mouseY, fade);
        drawSidebar(g, mouseX, mouseY, fade);
        drawFeed(g, mouseX, mouseY, fade);
        drawFooter(g, fade);

        super.extractRenderState(g, mouseX, mouseY, partialTick);

        // Tooltip is intentionally outside scissor and drawn last.
        if (hoveredEntry != null) drawTooltip(g, hoveredEntry, mouseX, mouseY, fade);
    }

    private void drawPanel(GuiGraphicsExtractor g, float fade) {
        // Outer drop shadow.
        g.fill(panelX + 5, panelY + 7, panelX + panelW + 5, panelY + panelH + 7, alpha(0x44000000, fade));
        g.fill(panelX + 2, panelY + 3, panelX + panelW + 2, panelY + panelH + 3, alpha(0x33000000, fade));

        // Deep obsidian-slate gradient body.
        g.fillGradient(panelX, panelY, panelX + panelW, panelY + panelH,
                alpha(0xF00C101A, fade), alpha(0xF2121826, fade));

        // Warm-gold hairline + dark inner bevel.
        g.outline(panelX, panelY, panelW, panelH, alpha(GOLD, fade));
        g.outline(panelX + 1, panelY + 1, panelW - 2, panelH - 2, alpha(INNER_BEVEL, fade));

        // Gold L-shaped corner brackets.
        corner(g, panelX, panelY, 1, 1, fade);
        corner(g, panelX + panelW, panelY, -1, 1, fade);
        corner(g, panelX, panelY + panelH, 1, -1, fade);
        corner(g, panelX + panelW, panelY + panelH, -1, -1, fade);

        // Header/footer separators.
        g.fill(panelX + 8, panelY + HEADER_H - 1, panelX + panelW - 8, panelY + HEADER_H, alpha(0x66232C42, fade));
        g.fill(panelX + 8, footerY, panelX + panelW - 8, footerY + 1, alpha(0x66232C42, fade));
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
        // Flanking 3D icons.
        g.item(resolveIcon("relicbound:relic_shard"), panelX + PAD, panelY + 9);

        String title = "RELICBOUND CODEX";
        int titleX = panelX + 30;
        g.text(font, title, titleX, panelY + 11, alpha(GOLD_LIGHT, fade), true);
        g.item(resolveIcon("minecraft:enchanted_book"),
                titleX + font.width(title) + 6, panelY + 9);

        // Overall completion counter + slim gold-amber bar.
        int total = 0;
        int claimed = 0;
        for (QuestSyncPayload.QuestEntry e : cachedEntries) {
            if (e.infoOnly() || e.target() <= 0) continue;
            total++;
            if (e.claimed()) claimed++;
        }
        int pct = total == 0 ? 0 : Math.round(100.0f * claimed / total);
        String counter = claimed + "/" + total + " \u2022 " + pct + "%";
        int counterX = closeX - 10 - font.width(counter);
        g.text(font, counter, counterX, panelY + 8, alpha(0xFFE8C98A, fade), true);

        int barW = 74;
        int barX = closeX - 10 - barW;
        int barY = panelY + 20;
        g.fill(barX, barY, barX + barW, barY + 3, alpha(0xFF1A2233, fade));
        int fillW = total == 0 ? 0 : (int) (barW * (claimed / (float) total));
        if (fillW > 0) {
            g.fillGradient(barX, barY, barX + fillW, barY + 3,
                    alpha(0xFFFFC24A, fade), alpha(0xFFB07A22, fade));
        }

        // Custom close button with hover crimson highlight.
        boolean hover = in(mouseX, mouseY, closeX, closeY, closeW, closeH);
        g.fill(closeX, closeY, closeX + closeW, closeY + closeH,
                alpha(hover ? 0xFF5A1F2A : 0x2A101826, fade));
        g.outline(closeX, closeY, closeW, closeH, alpha(hover ? 0xFFFF6B7F : GOLD, fade));
        g.centeredText(font, "\u2715", closeX + closeW / 2, closeY + 3,
                alpha(hover ? 0xFFFF9AA8 : 0xFFC89B3C, fade));
    }

    private void drawSidebar(GuiGraphicsExtractor g, int mouseX, int mouseY, float fade) {
        g.text(font, "CHAPTERS", sideX + 6, sideY + 1, alpha(0xFF7E8AA3, fade), false);

        for (int i = 0; i < CHAPTERS.length; i++) {
            int y = chapterRowY(i);
            int rowH = chapterRowH - 2;
            boolean active = i == activeTab;
            boolean hover = in(mouseX, mouseY, sideX, y, sideW, rowH);

            if (active || hover) {
                g.fill(sideX, y, sideX + sideW, y + rowH,
                        alpha(active ? 0xFF1B2438 : 0x661A2232, fade));
            }
            if (active) {
                // Glowing gold active chapter accent.
                g.fill(sideX, y, sideX + 3, y + rowH, alpha(0xFFFFC24A, fade));
                g.fill(sideX + 3, y, sideX + 4, y + rowH, alpha(0x66FFD786, fade));
            }

            ItemStack icon = chapterIcon(i);
            int iconY = y + (rowH - 16) / 2;
            g.item(icon, sideX + 6, iconY);

            int nameColor = active ? 0xFFF3E3BD : (hover ? 0xFFE6ECF8 : 0xFF9AA6BE);
            g.text(font, trim(CHAPTERS[i], Math.max(12, sideW - 25 - 26)),
                    sideX + 25, y + (rowH - 8) / 2, alpha(nameColor, fade), active);

            boolean ready = chapterHasReady(i) || chapterHasUnclaimedHint(i);
            int total = chapterTotal(i);
            String fraction = total > 0
                    ? chapterClaimed(i) + "/" + total
                    : String.valueOf(entriesFor(i).size());
            int fracRight = sideX + sideW - 6 - (ready ? 7 : 0);
            g.text(font, fraction, fracRight - font.width(fraction), y + (rowH - 8) / 2,
                    alpha(active ? 0xFFE8C98A : 0xFF6F7C94, fade), false);

            if (ready) {
                int dotX = sideX + sideW - 7;
                int dotY = y + rowH / 2 - 2;
                g.fill(dotX, dotY, dotX + 4, dotY + 4, alpha(0xFFFFC24A, fade));
                g.outline(dotX - 1, dotY - 1, 6, 6, alpha(0x99FFE08A, fade));
            }
        }
    }

    private ItemStack chapterIcon(int chapter) {
        for (QuestSyncPayload.QuestEntry e : entriesFor(chapter)) {
            return resolveIcon(e.iconId());
        }
        return resolveIcon(CHAPTER_ICONS[chapter]);
    }

    private void drawFeed(GuiGraphicsExtractor g, int mouseX, int mouseY, float fade) {
        List<QuestSyncPayload.QuestEntry> entries = currentTabEntries();

        if (entries.isEmpty()) {
            g.centeredText(font, Component.literal("No entries in this chapter yet.")
                            .withStyle(ChatFormatting.GRAY),
                    feedX + feedW / 2, feedY + feedH / 2 - 4, alpha(0xFF7E8AA3, fade));
            return;
        }

        boolean overFeed = in(mouseX, mouseY, feedX, feedY, feedW, feedH);

        // Scissored list: try/finally guarantees the GL scissor can never leak.
        g.enableScissor(feedX, feedY, feedX + feedW, feedY + feedH);
        try {
            int y = feedY + 2 - (int) Math.round(scroll);
            for (QuestSyncPayload.QuestEntry e : entries) {
                if (y + CARD_H >= feedY - 1 && y <= feedY + feedH + 1) {
                    drawCard(g, e, feedX, y, feedW - 6, mouseX, mouseY, overFeed, fade);
                }
                y += CARD_H + CARD_GAP;
            }
        } finally {
            g.disableScissor();
        }

        drawScrollbar(g, mouseX, mouseY, fade);
    }

    private void drawCard(GuiGraphicsExtractor g, QuestSyncPayload.QuestEntry e, int x, int y, int w,
                          int mouseX, int mouseY, boolean overFeed, float fade) {
        boolean info = e.infoOnly() || e.target() <= 0;
        boolean unlock = e.id() != null && e.id().startsWith("unlock_hint:");
        boolean done = e.target() > 0 && e.progress() >= e.target();
        boolean claimed = e.claimed();

        int border;
        int top;
        int bottom;
        if (claimed) {
            border = 0xFF3F7A5A;
            top = 0xE6121B22;
            bottom = 0xE610161C;
        } else if (done && !info) {
            border = 0xFFE8C565;
            top = 0xF0161E2B;
            bottom = 0xF0111724;
        } else if (info) {
            border = 0xFFC9973C;
            top = 0xE6141A24;
            bottom = 0xE6111620;
        } else {
            border = 0xFF4A5A7E;
            top = 0xE6121826;
            bottom = 0xE60E131D;
        }

        g.fillGradient(x, y, x + w, y + CARD_H, alpha(top, fade), alpha(bottom, fade));
        g.outline(x, y, w, CARD_H, alpha(border, fade));

        // Framed 24x24 medallion with the resolved 3D item icon.
        int mx = x + 6;
        int my = y + (CARD_H - 24) / 2;
        g.fill(mx, my, mx + 24, my + 24, alpha(0xCC0A0F18, fade));
        g.outline(mx, my, 24, 24, alpha(border, fade));
        g.item(resolveIcon(e.iconId()), mx + 4, my + 4);

        int buttonW = Math.min(62, Math.max(42, w / 3));
        int textX = x + 36;
        int textW = Math.max(20, w - 36 - buttonW - 12);

        int titleColor = claimed ? 0xFF9FE0B5 : (done && !info ? 0xFFFFE0A0 : 0xFFEDE6D6);
        g.text(font, trim(safe(e.title()), textW), textX, y + 5, alpha(titleColor, fade), true);
        g.text(font, trim(safe(e.desc()), textW), textX, y + 16, alpha(0xFF9AA6BE, fade), false);

        if (!info && e.target() > 0) {
            String progressText = e.progress() + "/" + e.target();
            int labelW = font.width(progressText);
            int barW = Math.max(20, textW - labelW - 6);
            int barY = y + 30;
            g.fill(textX, barY, textX + barW, barY + 4, alpha(0xFF202A3D, fade));
            float frac = Math.max(0.0f, Math.min(1.0f, e.progress() / (float) e.target()));
            int fill = (int) (barW * frac);
            int barColor = claimed ? 0xFF3F7A5A : (done ? 0xFFE8C565 : 0xFF6E86C8);
            if (fill > 0) {
                g.fill(textX, barY, textX + fill, barY + 4, alpha(barColor, fade));
            }
            g.text(font, progressText, textX + barW + 6, barY - 2,
                    alpha(done ? 0xFFFFE0A0 : 0xFF98A6C0, fade), false);
        }

        String reward = e.rewardText() == null ? "" : e.rewardText();
        if (!info && !reward.isEmpty()) {
            String pill = "Reward: " + reward;
            int pillW = Math.min(textW, font.width(pill) + 10);
            int pillY = y + 38;
            g.fill(textX, pillY, textX + pillW, pillY + 12, alpha(0x552A2113, fade));
            g.outline(textX, pillY, pillW, 12, alpha(0x66C89B3C, fade));
            g.text(font, trim(pill, pillW - 8), textX + 4, pillY + 2,
                    alpha(0xFFE8C565, fade), false);
        }

        // Right-side custom action pill.
        int bx = x + w - buttonW - 8;
        int by = y + (CARD_H - 18) / 2;
        boolean hoverBtn = in(mouseX, mouseY, bx, by, buttonW, 18);

        if (unlock) {
            drawActionPill(g, bx, by, buttonW, 18, "UNLOCK",
                    0xFFC9973C, 0xFF3A2A12, 0xFF241A0C, 0xFFFFD786, hoverBtn, fade);
            actionHits.add(new ActionHit(bx, by, buttonW, 18, e.id()));
        } else if (claimed) {
            String claimedLabel = info ? "FOUND" : (buttonW >= 56 ? "\u2714 CLAIMED" : "DONE");
            drawActionPill(g, bx, by, buttonW, 18, claimedLabel,
                    0xFF3F7A5A, 0xFF14241C, 0xFF101A15, 0xFF9FE0B5, false, fade);
        } else if (info) {
            drawActionPill(g, bx, by, buttonW, 18, "INFO",
                    0xFFC9973C, 0xFF2A2213, 0xFF1C180D, 0xFFE8C565, false, fade);
        } else if (done) {
            drawActionPill(g, bx, by, buttonW, 18, "CLAIM",
                    0xFF54C98A, 0xFF1B3A2A, 0xFF163024, 0xFFFFE08A, hoverBtn, fade);
            actionHits.add(new ActionHit(bx, by, buttonW, 18, "claim:" + e.id()));
        } else {
            drawActionPill(g, bx, by, buttonW, 18, e.progress() + "/" + e.target(),
                    0xFF4A5A7E, 0xFF161D2B, 0xFF101521, 0xFFB8C4DC, false, fade);
        }

        if (overFeed && in(mouseX, mouseY, x, y, w, CARD_H)) {
            hoveredEntry = e;
        }
    }

    private void drawActionPill(GuiGraphicsExtractor g, int x, int y, int w, int h, String label,
                                int edge, int top, int bottom, int textColor, boolean hover, float fade) {
        g.fillGradient(x, y, x + w, y + h, alpha(top, fade), alpha(bottom, fade));
        if (hover) {
            g.fill(x + 1, y + 1, x + w - 1, y + h - 1, alpha(0x2AFFD786, fade));
        }
        g.outline(x, y, w, h, alpha(hover ? 0xFFFFD786 : edge, fade));
        g.centeredText(font, Component.literal(label), x + w / 2, y + (h - 8) / 2,
                alpha(textColor, fade));
    }

    private void drawScrollbar(GuiGraphicsExtractor g, int mouseX, int mouseY, float fade) {
        double max = maxScroll();
        scrollThumbH = 0;
        if (max <= 0.0 || feedH <= 0) return;

        int content = (int) Math.round(max + feedH);
        scrollThumbH = Math.max(16, (int) (trackH * (feedH / (double) content)));
        int range = Math.max(0, trackH - scrollThumbH);
        scrollThumbY = trackY + (int) Math.round(range * (scroll / max));

        g.fill(trackX, trackY, trackX + 3, trackY + trackH, alpha(0x66223048, fade));

        boolean hover = in(mouseX, mouseY, trackX - 2, scrollThumbY, 7, scrollThumbH);
        int thumbColor = (hover || draggingScroll) ? 0xFFFFD786 : GOLD;
        g.fill(trackX - 1, scrollThumbY, trackX + 4, scrollThumbY + scrollThumbH,
                alpha(thumbColor, fade));
        g.outline(trackX - 1, scrollThumbY, 5, scrollThumbH, alpha(0xAA232C42, fade));
    }

    private void drawFooter(GuiGraphicsExtractor g, float fade) {
        int total = chapterTotal(activeTab);
        String summary = total > 0
                ? CHAPTERS[activeTab] + " \u2022 " + chapterClaimed(activeTab) + "/" + total + " complete"
                : CHAPTERS[activeTab] + " \u2022 " + entriesFor(activeTab).size() + " entries";
        g.text(font, summary, panelX + PAD, footerY + 4, alpha(0xFFE8C98A, fade), false);

        String hint = "Scroll to browse \u2022 Hover for full details \u2022 J / ESC to close";
        int hintX = panelX + panelW - PAD - font.width(hint);
        if (hintX > panelX + PAD + font.width(summary) + 12) {
            g.text(font, hint, hintX, footerY + 4, alpha(0xFF6F7C94, fade), false);
        }
    }

    private void drawTooltip(GuiGraphicsExtractor g, QuestSyncPayload.QuestEntry e,
                             int mouseX, int mouseY, float fade) {
        int pad = 4;
        int lineH = 9;
        int maxW = Math.min(168, width - 16);
        int textW = maxW - pad * 2;

        List<String> lines = new ArrayList<>();
        lines.addAll(wrap(safe(e.desc()), textW));
        String reward = safe(e.rewardText());
        if (!reward.isEmpty()) lines.add("Reward: " + reward);
        if (lines.isEmpty()) return;

        int widest = 0;
        for (String line : lines) {
            widest = Math.max(widest, font.width(line));
        }
        int w = Math.min(maxW, Math.max(48, widest + pad * 2));
        int h = pad * 2 + lines.size() * lineH;

        int x = mouseX + 12;
        int y = mouseY + 12;
        if (x + w > width - 6) x = width - w - 6;
        if (y + h > height - 6) y = mouseY - h - 10;
        x = Math.max(6, Math.min(x, Math.max(6, width - w - 6)));
        y = Math.max(6, Math.min(y, Math.max(6, height - h - 6)));

        g.fill(x + 3, y + 3, x + w + 3, y + h + 3, alpha(0x66000000, fade));
        g.fill(x, y, x + w, y + h, alpha(0xF0080C14, fade));
        g.outline(x, y, w, h, alpha(GOLD, fade));
        g.fill(x, y, x + w, y + 2, alpha(GOLD, fade));

        int ty = y + pad;
        for (String line : lines) {
            int color = line.startsWith("Reward: ") ? 0xFFE8C565 : 0xFFD9DEEA;
            g.text(font, trim(line, w - pad * 2), x + pad, ty, alpha(color, fade), false);
            ty += lineH;
        }
    }

    private static int alpha(int color, float fade) {
        int a = (color >>> 24) & 0xFF;
        int scaled = Math.max(0, Math.min(255, Math.round(a * fade)));
        return (scaled << 24) | (color & 0x00FFFFFF);
    }

    private static boolean in(int px, int py, int x, int y, int w, int h) {
        return px >= x && px < x + w && py >= y && py < y + h;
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

            for (int i = 0; i < CHAPTERS.length; i++) {
                if (in(mx, my, sideX, chapterRowY(i), sideW, chapterRowH - 2)) {
                    if (activeTab != i) {
                        activeTab = i;
                        scroll = 0.0;
                        playClick();
                    }
                    return true;
                }
            }

            if (maxScroll() > 0.0) {
                if (scrollThumbH > 0 && in(mx, my, trackX - 2, scrollThumbY, 7, scrollThumbH)) {
                    draggingScroll = true;
                    dragGrabOffset = my - scrollThumbY;
                    return true;
                }
                if (in(mx, my, trackX - 3, trackY, 9, trackH)) {
                    int range = Math.max(1, trackH - scrollThumbH);
                    double frac = (my - trackY - scrollThumbH / 2.0) / range;
                    scroll = Math.max(0.0, Math.min(maxScroll(), frac * maxScroll()));
                    draggingScroll = true;
                    dragGrabOffset = scrollThumbH / 2.0;
                    return true;
                }
            }

            for (ActionHit hit : actionHits) {
                if (in(mx, my, feedX, feedY, feedW, feedH)
                        && in(mx, my, hit.x, hit.y, hit.w, hit.h)) {
                    playClick();
                    ClientPlayNetworking.send(new QuestActionPayload(hit.action));
                    return true;
                }
            }
        }
        return super.mouseClicked(event, isDoubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (draggingScroll) {
            double max = maxScroll();
            int range = trackH - scrollThumbH;
            if (max > 0.0 && range > 0) {
                double thumbTop = event.y() - dragGrabOffset;
                double frac = (thumbTop - trackY) / (double) range;
                scroll = Math.max(0.0, Math.min(max, frac * max));
            }
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (draggingScroll) {
            draggingScroll = false;
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (maxScroll() > 0.0
                && in((int) mouseX, (int) mouseY, feedX, feedY, feedW, feedH)) {
            scroll -= scrollY * 18.0;
            clampScroll();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        // Footer promises "J / ESC to close".
        if (event.key() == GLFW.GLFW_KEY_J || event.key() == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        return super.keyPressed(event);
    }

    private static void playClick() {
        Minecraft mc = Minecraft.getInstance();
        mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK.value(), 1.0f));
    }

    // ------------------------------------------------------------------
    // Text helpers
    // ------------------------------------------------------------------

    private List<String> wrap(String text, int maxWidth) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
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
}
