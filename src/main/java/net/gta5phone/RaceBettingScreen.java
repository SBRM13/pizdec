package net.gta5phone;

import com.mojang.blaze3d.systems.RenderSystem;
import net.gta5phone.RaceLobbyData.LobbyPlayer;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Pre-race betting screen styled after image_eab082.jpg:
 * - Sunny beach & sea background (beach_bg.png)
 * - Dark navy-blue "СТАВКИ" / "ПЕРСОНАЖ" headers
 * - All lobby players standing still in a single horizontal row (no spinning)
 * - Left/Right arrows smoothly slide the camera along the row
 * - Bet input (default 1000) + -/+ controls, total bets readout
 * - Helmet toggle button ("Надеть шлем" / "Снять шлем") when inspecting yourself
 * - 30-second countdown timer in bottom-right that fades to black and launches the race
 */
public class RaceBettingScreen extends Screen {
    private static final Identifier BEACH_BG = Identifier.of(Gta5PhoneClient.MOD_ID, "textures/gui/beach_bg.png");

    private static final int NAVY_HEADER = 0xE6153458;
    private static final int NAVY_ACCENT = 0xFF2B6CB0;
    private static final int PANEL_BG = 0xC80B1626;
    private static final int PANEL_ALT = 0xA8112238;
    private static final int DIVIDER = 0x33FFFFFF;
    private static final int TEXT_WHITE = 0xFFF8FAFC;
    private static final int TEXT_MUTED = 0xFFCBD5E1;
    private static final int TEXT_GREEN = 0xFF4ADE80;

    private final boolean testMode;
    private final List<LobbyPlayer> players = new ArrayList<>();
    private final UUID localUuid;

    private int focusedIndex = 0;
    private float cameraIndex = 0.0f; // smoothly lerped toward focusedIndex

    private TextFieldWidget betField;
    private int currentDraftBet = RaceLobbyData.DEFAULT_BET;

    private float timerSeconds = 30.0f;
    private boolean startingRace = false;
    private float fadeToBlack = 0.0f;
    private long lastNanos = System.nanoTime();

    // Cached button rects
    private int prevBtnX, prevBtnY, prevBtnW, prevBtnH;
    private int nextBtnX, nextBtnY, nextBtnW, nextBtnH;
    private int minusBtnX, minusBtnY, minusBtnW, minusBtnH;
    private int plusBtnX, plusBtnY, plusBtnW, plusBtnH;
    private int placeBetBtnX, placeBetBtnY, placeBetBtnW, placeBetBtnH;
    private int helmetBtnX, helmetBtnY, helmetBtnW, helmetBtnH;
    private int panelX, panelY, panelW;

    public RaceBettingScreen(boolean testMode) {
        super(Text.literal("Ставки — Подготовка к гонке"));
        this.testMode = testMode;
        MinecraftClient client = MinecraftClient.getInstance();
        this.localUuid = (client != null && client.player != null) ? client.player.getUuid() : null;
    }

    @Override
    protected void init() {
        super.init();
        MinecraftClient client = this.client != null ? this.client : MinecraftClient.getInstance();
        RaceLobbyData.ensureHost(client, testMode);
        this.players.clear();
        this.players.addAll(RaceLobbyData.getLobbyPlayers(testMode));

        // Start focused on local player
        int selfIdx = 0;
        for (int i = 0; i < players.size(); i++) {
            if (players.get(i).uuid().equals(localUuid)) {
                selfIdx = i;
                break;
            }
        }
        this.focusedIndex = selfIdx;
        this.cameraIndex = selfIdx;

        computeLayout();

        betField = new TextFieldWidget(
                this.textRenderer,
                panelX + 34, panelY + 56, panelW - 68, 16,
                Text.literal("Ставка")
        );
        betField.setMaxLength(7);
        betField.setText(String.valueOf(currentDraftBet));
        betField.setChangedListener(text -> {
            String digits = text.replaceAll("[^0-9]", "");
            if (!digits.equals(text)) {
                betField.setText(digits);
                return;
            }
            if (digits.isEmpty()) {
                currentDraftBet = 0;
            } else {
                try {
                    currentDraftBet = Math.min(RaceLobbyData.getBalance(), Integer.parseInt(digits));
                } catch (NumberFormatException ignored) {
                    currentDraftBet = RaceLobbyData.DEFAULT_BET;
                }
            }
        });
        this.addDrawableChild(betField);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    private void computeLayout() {
        panelX = Math.max(18, this.width / 22);
        panelY = 48;
        panelW = Math.min(200, Math.max(158, this.width / 3));

        prevBtnX = panelX + 6;
        prevBtnY = panelY + 21;
        prevBtnW = 16;
        prevBtnH = 16;

        nextBtnX = panelX + panelW - 22;
        nextBtnY = panelY + 21;
        nextBtnW = 16;
        nextBtnH = 16;

        minusBtnX = panelX + 8;
        minusBtnY = panelY + 56;
        minusBtnW = 22;
        minusBtnH = 16;

        plusBtnX = panelX + panelW - 30;
        plusBtnY = panelY + 56;
        plusBtnW = 22;
        plusBtnH = 16;

        placeBetBtnX = panelX + 8;
        placeBetBtnY = panelY + 78;
        placeBetBtnW = panelW - 16;
        placeBetBtnH = 18;

        helmetBtnX = panelX + 8;
        helmetBtnY = panelY + 150;
        helmetBtnW = panelW - 16;
        helmetBtnH = 19;
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        // Draw crisp sunny beach background (no blur!)
        RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
        context.drawTexture(BEACH_BG, 0, 0, this.width, this.height, 0, 0, 1280, 720, 1280, 720);
        // Subtle light vignette at top for header legibility
        context.fillGradient(0, 0, this.width, 64, 0x66061224, 0x00061224);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        long now = System.nanoTime();
        float dt = (now - lastNanos) / 1_000_000_000.0f;
        lastNanos = now;
        if (dt < 0.0f) dt = 0.0f;
        if (dt > 0.05f) dt = 0.05f;

        computeLayout();

        // Smooth camera horizontal lerp toward focused player
        cameraIndex += (focusedIndex - cameraIndex) * Math.min(1.0f, dt * 8.0f);

        if (!startingRace) {
            timerSeconds = Math.max(0.0f, timerSeconds - dt);
            if (timerSeconds <= 0.0f) {
                startingRace = true;
                PhoneSounds.play(PhoneSounds.PHONE_SELECT, 1.15f, 0.8f);
            }
        } else {
            fadeToBlack = Math.min(1.0f, fadeToBlack + dt * 1.4f);
            if (fadeToBlack >= 1.0f) {
                MinecraftClient client = this.client != null ? this.client : MinecraftClient.getInstance();
                if (client != null) {
                    client.setScreen(null);
                    RaceSessionClient.beginRaceFromBetting(client);
                }
                return;
            }
        }

        // 1. Bright sunny beach background
        this.renderBackground(context, mouseX, mouseY, delta);

        // 2. Render all lobby players standing in ONE stationary row (not spinning!)
        renderPlayersRow(context);

        // 3. Top title & dark navy header bars (matching image_eab082.jpg)
        renderHeaderAndBetPanel(context, mouseX, mouseY);

        // 4. TextFieldWidget for bet amount
        if (betField != null) {
            betField.setX(panelX + 34);
            betField.setY(panelY + 56);
            betField.setWidth(panelW - 68);
            betField.render(context, mouseX, mouseY, delta);
        }

        // 5. 30-second countdown timer in bottom-right corner
        renderTimerCorner(context);

        // 6. Black transition overlay when countdown hits 0
        if (fadeToBlack > 0.001f) {
            int alpha = Math.round(fadeToBlack * 255.0f);
            context.fill(0, 0, this.width, this.height, (alpha << 24) | 0x050608);
            if (fadeToBlack > 0.45f) {
                drawCenteredScaledText(context, "ЗАГРУЗКА ТРАССЫ...", this.width / 2.0f, this.height / 2.0f - 4, 1.3f, TEXT_WHITE, true);
            }
        }
    }

    private void renderPlayersRow(DrawContext context) {
        if (players.isEmpty()) {
            return;
        }
        int focusCenterX = Math.round(this.width * 0.62f);
        int feetCenterY = Math.round(this.height * 0.64f);
        float spacing = Math.max(92.0f, this.width * 0.16f);

        for (int i = 0; i < players.size(); i++) {
            float rel = i - cameraIndex;
            if (Math.abs(rel) > 3.2f) {
                continue;
            }
            LobbyPlayer p = players.get(i);
            int screenX = Math.round(focusCenterX + rel * spacing);
            boolean isFocused = (i == focusedIndex);
            float scale = isFocused ? Math.min(78.0f, this.height * 0.25f) : Math.min(62.0f, this.height * 0.20f);
            float facingYaw = 180.0f; // facing camera directly, stationary (NOT spinning)
            boolean isSelf = p.uuid().equals(localUuid);
            boolean showHelmet = isSelf && RaceLobbyData.isLocalHelmetOn();

            // Subtle shadow on sand under player feet
            int sw = Math.round(scale * 0.55f);
            int sy = feetCenterY + Math.round(scale * 0.96f);
            context.fill(screenX - sw, sy, screenX + sw, sy + 5, 0x44000000);

            PlayerSkinModelRenderer.render(context, p.skinTextures(), screenX, feetCenterY, scale, facingYaw, 0.0f, showHelmet);

            // Name tag beneath or above focused player
            if (isFocused) {
                int tagY = feetCenterY + Math.round(scale * 1.06f);
                String tag = p.name();
                int tw = this.textRenderer.getWidth(tag) + 14;
                context.fill(screenX - tw / 2, tagY, screenX + tw / 2, tagY + 14, NAVY_HEADER);
                context.fill(screenX - tw / 2, tagY, screenX + tw / 2, tagY + 1, NAVY_ACCENT);
                drawCenteredScaledText(context, tag, screenX, tagY + 3.5f, 0.85f, TEXT_WHITE, true);
            }
        }
    }

    private void renderHeaderAndBetPanel(DrawContext context, int mouseX, int mouseY) {
        // Top title (matching image_eab082.jpg)
        MatrixStack m = context.getMatrices();
        m.push();
        m.translate(panelX, 14, 0);
        m.scale(1.45f, 1.45f, 1.0f);
        context.drawText(this.textRenderer, "Гонка — Ставки", 0, 0, TEXT_WHITE, true);
        m.pop();

        drawScaledText(context, "Стрелочки ← → — осмотреть игроков  •  Шлем доступен на своём персонаже",
                panelX, 31, 0.72f, 0xFFE2E8F0, true);

        // Right-side "ПЕРСОНАЖ" navy header strip
        int charHeaderX = panelX + panelW + 6;
        int charHeaderW = this.width - charHeaderX - 18;
        if (charHeaderW > 60) {
            context.fill(charHeaderX, panelY, charHeaderX + charHeaderW, panelY + 16, NAVY_HEADER);
            drawCenteredScaledText(context, "ПЕРСОНАЖ", charHeaderX + charHeaderW / 2.0f, panelY + 4.5f, 0.80f, TEXT_WHITE, true);
        }

        // Left "СТАВКИ" panel
        LobbyPlayer focused = players.isEmpty() ? null : players.get(MathHelper.clamp(focusedIndex, 0, players.size() - 1));
        boolean isSelf = focused != null && focused.uuid().equals(localUuid);
        int panelH = isSelf ? 176 : 146;
        context.fill(panelX, panelY, panelX + panelW, panelY + panelH, PANEL_BG);
        context.fill(panelX, panelY, panelX + panelW, panelY + 16, NAVY_HEADER);
        drawCenteredScaledText(context, "СТАВКИ", panelX + panelW / 2.0f, panelY + 4.5f, 0.80f, TEXT_WHITE, true);

        // Player selector row: < Name >
        boolean hovPrev = isInside(mouseX, mouseY, prevBtnX, prevBtnY, prevBtnW, prevBtnH);
        boolean hovNext = isInside(mouseX, mouseY, nextBtnX, nextBtnY, nextBtnW, nextBtnH);
        context.fill(prevBtnX, prevBtnY, prevBtnX + prevBtnW, prevBtnY + prevBtnH, hovPrev ? NAVY_ACCENT : 0xFF1F2D42);
        context.fill(nextBtnX, nextBtnY, nextBtnX + nextBtnW, nextBtnY + nextBtnH, hovNext ? NAVY_ACCENT : 0xFF1F2D42);
        drawCenteredScaledText(context, "<", prevBtnX + prevBtnW / 2.0f, prevBtnY + 4.5f, 0.80f, TEXT_WHITE, true);
        drawCenteredScaledText(context, ">", nextBtnX + nextBtnW / 2.0f, nextBtnY + 4.5f, 0.80f, TEXT_WHITE, true);
        String focusName = focused != null ? focused.name() : "—";
        drawCenteredScaledText(context, focusName, panelX + panelW / 2.0f, prevBtnY + 4.5f, 0.80f, TEXT_WHITE, true);
        context.fill(panelX + 4, panelY + 41, panelX + panelW - 4, panelY + 42, DIVIDER);

        drawScaledText(context, "Ваша ставка ($)", panelX + 8, panelY + 45, 0.68f, TEXT_MUTED, false);

        // - / + buttons around TextFieldWidget
        boolean hovMin = isInside(mouseX, mouseY, minusBtnX, minusBtnY, minusBtnW, minusBtnH);
        boolean hovPlus = isInside(mouseX, mouseY, plusBtnX, plusBtnY, plusBtnW, plusBtnH);
        context.fill(minusBtnX, minusBtnY, minusBtnX + minusBtnW, minusBtnY + minusBtnH, hovMin ? NAVY_ACCENT : 0xFF1F2D42);
        context.fill(plusBtnX, plusBtnY, plusBtnX + plusBtnW, plusBtnY + plusBtnH, hovPlus ? NAVY_ACCENT : 0xFF1F2D42);
        drawCenteredScaledText(context, "-", minusBtnX + minusBtnW / 2.0f, minusBtnY + 4.5f, 0.90f, TEXT_WHITE, true);
        drawCenteredScaledText(context, "+", plusBtnX + plusBtnW / 2.0f, plusBtnY + 4.5f, 0.85f, TEXT_WHITE, true);

        // Confirm bet button
        boolean hovBet = isInside(mouseX, mouseY, placeBetBtnX, placeBetBtnY, placeBetBtnW, placeBetBtnH);
        context.fill(placeBetBtnX, placeBetBtnY, placeBetBtnX + placeBetBtnW, placeBetBtnY + placeBetBtnH,
                hovBet ? 0xFF2563EB : NAVY_ACCENT);
        drawCenteredScaledText(context, "Поставить " + currentDraftBet + " $",
                placeBetBtnX + placeBetBtnW / 2.0f, placeBetBtnY + 5.0f, 0.74f, TEXT_WHITE, true);

        // Stats rows
        int curBet = focused != null ? RaceLobbyData.getBet(focused.uuid()) : 0;
        drawRow(context, panelX + 6, panelY + 102, panelW - 12, "На этого игрока", curBet + " $", TEXT_GREEN);
        drawRow(context, panelX + 6, panelY + 116, panelW - 12, "Общая сумма ставок", RaceLobbyData.getTotalBets() + " $", TEXT_WHITE);
        drawRow(context, panelX + 6, panelY + 130, panelW - 12, "Баланс", RaceLobbyData.getBalance() + " $", TEXT_MUTED);

        // Helmet toggle button ONLY when inspecting yourself
        if (isSelf) {
            boolean helmetOn = RaceLobbyData.isLocalHelmetOn();
            boolean hovH = isInside(mouseX, mouseY, helmetBtnX, helmetBtnY, helmetBtnW, helmetBtnH);
            int hBg = hovH ? 0xFF0E7490 : (helmetOn ? 0xFF155E75 : 0xFF1F2D42);
            context.fill(helmetBtnX, helmetBtnY, helmetBtnX + helmetBtnW, helmetBtnY + helmetBtnH, hBg);
            context.fill(helmetBtnX, helmetBtnY, helmetBtnX + helmetBtnW, helmetBtnY + 1, 0x55FFFFFF);
            String hText = helmetOn ? "Снять шлем" : "Надеть шлем";
            drawCenteredScaledText(context, hText, helmetBtnX + helmetBtnW / 2.0f, helmetBtnY + 5.5f, 0.76f, TEXT_WHITE, true);
        }
    }

    private void drawRow(DrawContext context, int x, int y, int w, String label, String val, int valColor) {
        context.fill(x, y + 12, x + w, y + 13, DIVIDER);
        drawScaledText(context, label, x + 2, y + 2.5f, 0.64f, TEXT_MUTED, false);
        int vw = Math.round(this.textRenderer.getWidth(val) * 0.66f);
        drawScaledText(context, val, x + w - vw - 2, y + 2.5f, 0.66f, valColor, false);
    }

    private void renderTimerCorner(DrawContext context) {
        int sec = Math.max(0, (int) Math.ceil(timerSeconds));
        String timeText = String.format("0:%02d", sec);
        int bw = 82;
        int bh = 30;
        int bx = this.width - bw - 16;
        int by = this.height - bh - 14;
        context.fill(bx, by, bx + bw, by + bh, 0xD80A1220);
        context.fill(bx, by, bx + bw, by + 2, sec <= 5 ? 0xFFEF4444 : NAVY_ACCENT);
        drawCenteredScaledText(context, "СТАРТ ЧЕРЕЗ", bx + bw / 2.0f, by + 4, 0.56f, TEXT_MUTED, false);
        int tCol = sec <= 5 ? 0xFFF87171 : TEXT_WHITE;
        drawCenteredScaledText(context, timeText, bx + bw / 2.0f, by + 13, 1.25f, tCol, true);
    }

    private void shiftFocus(int delta) {
        if (players.isEmpty()) {
            return;
        }
        focusedIndex = (focusedIndex + delta + players.size()) % players.size();
        PhoneSounds.play(PhoneSounds.PHONE_NAV, 1.0f, 0.6f);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && !startingRace) {
            if (isInside(mouseX, mouseY, prevBtnX, prevBtnY, prevBtnW, prevBtnH)) {
                shiftFocus(-1);
                return true;
            }
            if (isInside(mouseX, mouseY, nextBtnX, nextBtnY, nextBtnW, nextBtnH)) {
                shiftFocus(1);
                return true;
            }
            if (isInside(mouseX, mouseY, minusBtnX, minusBtnY, minusBtnW, minusBtnH)) {
                currentDraftBet = Math.max(0, currentDraftBet - 250);
                if (betField != null) betField.setText(String.valueOf(currentDraftBet));
                PhoneSounds.play(PhoneSounds.PHONE_NAV, 0.9f, 0.55f);
                return true;
            }
            if (isInside(mouseX, mouseY, plusBtnX, plusBtnY, plusBtnW, plusBtnH)) {
                currentDraftBet = Math.min(RaceLobbyData.getBalance(), currentDraftBet + 250);
                if (betField != null) betField.setText(String.valueOf(currentDraftBet));
                PhoneSounds.play(PhoneSounds.PHONE_NAV, 1.1f, 0.55f);
                return true;
            }
            if (isInside(mouseX, mouseY, placeBetBtnX, placeBetBtnY, placeBetBtnW, placeBetBtnH)) {
                if (!players.isEmpty()) {
                    LobbyPlayer focused = players.get(focusedIndex);
                    RaceLobbyData.setBet(focused.uuid(), currentDraftBet);
                    PhoneSounds.play(PhoneSounds.PHONE_SELECT, 1.05f, 0.7f);
                }
                return true;
            }
            LobbyPlayer focused = players.isEmpty() ? null : players.get(focusedIndex);
            if (focused != null && focused.uuid().equals(localUuid)
                    && isInside(mouseX, mouseY, helmetBtnX, helmetBtnY, helmetBtnW, helmetBtnH)) {
                RaceLobbyData.toggleLocalHelmet();
                PhoneSounds.play(PhoneSounds.PHONE_SELECT, 1.0f, 0.65f);
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (!startingRace) {
            if (keyCode == GLFW.GLFW_KEY_LEFT) {
                shiftFocus(-1);
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_RIGHT) {
                shiftFocus(1);
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                if (!players.isEmpty()) {
                    RaceLobbyData.setBet(players.get(focusedIndex).uuid(), currentDraftBet);
                    PhoneSounds.play(PhoneSounds.PHONE_SELECT, 1.05f, 0.7f);
                }
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                this.close();
                return true;
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private static boolean isInside(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx <= x + w && my >= y && my <= y + h;
    }

    private void drawScaledText(DrawContext context, String text, float x, float y, float scale, int color, boolean shadow) {
        MatrixStack m = context.getMatrices();
        m.push();
        m.translate(x, y, 0.0f);
        m.scale(scale, scale, 1.0f);
        context.drawText(this.textRenderer, text, 0, 0, color, shadow);
        m.pop();
    }

    private void drawCenteredScaledText(DrawContext context, String text, float centerX, float y, float scale, int color, boolean shadow) {
        MatrixStack m = context.getMatrices();
        m.push();
        m.translate(centerX, y, 0.0f);
        m.scale(scale, scale, 1.0f);
        int tw = this.textRenderer.getWidth(text);
        context.drawText(this.textRenderer, text, -tw / 2, 0, color, shadow);
        m.pop();
    }
}
