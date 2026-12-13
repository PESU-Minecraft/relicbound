package com.relicbound.playtest;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.util.Util;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.phys.BlockHitResult;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Loopback-only HTTP/JSON bridge around a live Minecraft client.
 *
 * <p>Every read/action that touches game state is marshalled onto the client
 * render thread with {@link Minecraft#execute(Runnable)} and bounded by a
 * {@value #TIMEOUT_MS} ms timeout. The HTTP server itself only ever binds to
 * {@code 127.0.0.1}.</p>
 */
final class BridgeHttpServer {
    static final long TIMEOUT_MS = 3_000L;

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final String LOOPBACK = "127.0.0.1";

    private final int port;
    private final ChatLog chat = new ChatLog();

    private HttpServer server;
    private ExecutorService executor;
    private final AtomicReference<InputPlan> inputPlan = new AtomicReference<>();
    private final AtomicReference<BreakPlan> breakPlan = new AtomicReference<>();

    BridgeHttpServer(int port) {
        this.port = port;
    }

    void start() throws IOException {
        ClientReceiveMessageEvents.GAME.register((message, overlay) ->
                chat.add("game", message.getString(), clickCommand(message)));
        ClientReceiveMessageEvents.CHAT.register((message, signedContent, sender, params, timestamp) ->
                chat.add("chat", message.getString(), clickCommand(message)));
        ClientTickEvents.START_CLIENT_TICK.register(this::tickInputPlan);
        ClientTickEvents.START_CLIENT_TICK.register(this::tickBreakPlan);

        HttpServer http = HttpServer.create(new InetSocketAddress(InetAddress.getByName(LOOPBACK), port), 0);
        ExecutorService pool = Executors.newFixedThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "relicbound-playtest-bridge-http");
            thread.setDaemon(true);
            return thread;
        });
        http.setExecutor(pool);
        http.createContext("/health", guard(this::handleHealth));
        http.createContext("/state", guard(this::handleState));
        http.createContext("/chat", guard(this::handleChat));
        http.createContext("/gui/click", guard(this::handleClick));
        http.createContext("/input", guard(this::handleInput));
        http.createContext("/screenshot", guard(this::handleScreenshot));
        http.createContext("/respawn", guard(this::handleRespawn));
        http.createContext("/breakblock", guard(this::handleBreakBlock));
        http.start();

        this.server = http;
        this.executor = pool;
    }

    void stop() {
        HttpServer http = server;
        server = null;
        if (http != null) {
            http.stop(0);
        }
        ExecutorService pool = executor;
        executor = null;
        if (pool != null) {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------
    // HTTP handlers
    // ------------------------------------------------------------------

    private void handleHealth(HttpExchange exchange) throws Exception {
        sendJson(exchange, 200, onClient(this::healthObject));
    }

    private void handleState(HttpExchange exchange) throws Exception {
        sendJson(exchange, 200, onClient(this::stateObject));
    }

    private void handleChat(HttpExchange exchange) throws Exception {
        JsonObject request = readJson(exchange);
        JsonElement textElement = request.get("text");
        if (textElement == null || textElement.isJsonNull()) {
            throw new IllegalArgumentException("missing 'text'");
        }
        String text = textElement.getAsString();
        onClient(() -> {
            LocalPlayer player = requirePlayer();
            if (player.connection == null) {
                throw new IllegalStateException("client is not connected");
            }
            if (text.startsWith("/")) {
                player.connection.sendCommand(text.substring(1));
            } else {
                player.connection.sendChat(text);
            }
            return Boolean.TRUE;
        });

        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("sent", text);
        sendJson(exchange, 200, out);
    }

    private void handleClick(HttpExchange exchange) throws Exception {
        JsonObject request = readJson(exchange);
        int slot = intOr(request, "slot", -1);
        int button = intOr(request, "button", 0);
        boolean close = booleanOr(request, "close", false);
        String clickName = stringOr(request, "clickType", "PICKUP").toUpperCase(Locale.ROOT);
        ContainerInput clickType;
        try {
            clickType = ContainerInput.valueOf(clickName);
        } catch (IllegalArgumentException e) {
            JsonObject out = new JsonObject();
            out.addProperty("ok", false);
            out.addProperty("error", "unknown clickType: " + clickName);
            sendJson(exchange, 400, out);
            return;
        }

        onClient(() -> {
            Minecraft minecraft = Minecraft.getInstance();
            LocalPlayer player = requirePlayer();
            if (close) {
                player.closeContainer();
                return Boolean.TRUE;
            }
            if (slot < 0) {
                throw new IllegalArgumentException("slot must be >= 0");
            }
            if (minecraft.gameMode == null) {
                throw new IllegalStateException("game mode not ready");
            }
            AbstractContainerMenu menu = player.containerMenu != null ? player.containerMenu : player.inventoryMenu;
            minecraft.gameMode.handleContainerInput(menu.containerId, slot, button, clickType, player);
            return Boolean.TRUE;
        });

        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("slot", slot);
        out.addProperty("button", button);
        out.addProperty("clickType", clickType.name());
        out.addProperty("close", close);
        sendJson(exchange, 200, out);
    }

    private void handleInput(HttpExchange exchange) throws Exception {
        JsonObject request = readJson(exchange);
        InputPlan plan = new InputPlan();
        plan.forward = booleanOr(request, "forward", false);
        plan.back = booleanOr(request, "back", false);
        plan.left = booleanOr(request, "left", false);
        plan.right = booleanOr(request, "right", false);
        plan.jump = booleanOr(request, "jump", false);
        plan.sprint = booleanOr(request, "sprint", false);
        plan.sneak = booleanOr(request, "sneak", false);
        plan.attack = booleanOr(request, "attack", false);
        plan.use = booleanOr(request, "use", false);
        plan.hold = booleanOr(request, "hold", false);
        plan.yaw = request.has("yaw") && !request.get("yaw").isJsonNull() ? request.get("yaw").getAsFloat() : null;
        plan.pitch = request.has("pitch") && !request.get("pitch").isJsonNull() ? request.get("pitch").getAsFloat() : null;
        plan.slot = request.has("slot") && !request.get("slot").isJsonNull() ? request.get("slot").getAsInt() : -1;
        if (plan.slot > 8) {
            plan.slot = -1;
        }
        plan.ticks = Math.max(1, intOr(request, "ticks", 1));
        plan.remaining = plan.ticks;
        inputPlan.set(plan);

        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("ticks", plan.ticks);
        sendJson(exchange, 200, out);
    }

    private void handleRespawn(HttpExchange exchange) throws Exception {
        onClient(() -> {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.player != null) {
                minecraft.player.respawn();
            }
            return Boolean.TRUE;
        });
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        sendJson(exchange, 200, out);
    }

    private void handleBreakBlock(HttpExchange exchange) throws Exception {
        JsonObject request = readJson(exchange);
        int x = intOr(request, "x", 0);
        int y = intOr(request, "y", 0);
        int z = intOr(request, "z", 0);
        int ticks = Math.max(1, Math.min(200, intOr(request, "ticks", 30)));
        BreakPlan plan = new BreakPlan(new net.minecraft.core.BlockPos(x, y, z), ticks);
        breakPlan.set(plan);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("x", x);
        out.addProperty("y", y);
        out.addProperty("z", z);
        out.addProperty("ticks", ticks);
        sendJson(exchange, 200, out);
    }

    private void handleScreenshot(HttpExchange exchange) throws Exception {        String rawPath = queryParam(exchange.getRequestURI().getRawQuery(), "path");
        if (rawPath == null || rawPath.isBlank()) {
            rawPath = "/tmp/relicbound-playtest-screenshot.png";
        }
        File file = new File(rawPath).getAbsoluteFile();
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("cannot create screenshot directory: " + parent);
        }

        CompletableFuture<Boolean> saved = new CompletableFuture<>();
        File target = file;
        onClient(() -> {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.gameRenderer == null) {
                throw new IllegalStateException("renderer is not ready");
            }
            RenderTarget renderTarget = minecraft.gameRenderer.mainRenderTarget();
            Screenshot.takeScreenshot(renderTarget, image -> Util.ioPool().execute(() -> {
                try {
                    image.writeToFile(target.toPath());
                    saved.complete(true);
                } catch (Throwable t) {
                    saved.completeExceptionally(t);
                } finally {
                    image.close();
                }
            }));
            return Boolean.TRUE;
        });

        boolean ok;
        try {
            ok = saved.get(TIMEOUT_MS, TimeUnit.MILLISECONDS) || target.isFile();
        } catch (TimeoutException e) {
            ok = target.isFile();
        }

        JsonObject out = new JsonObject();
        out.addProperty("ok", ok);
        out.addProperty("path", target.getAbsolutePath());
        sendJson(exchange, ok ? 200 : 500, out);
    }

    // ------------------------------------------------------------------
    // Client-thread state snapshots
    // ------------------------------------------------------------------

    private JsonObject healthObject() {
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("playerName", player != null ? player.getName().getString() : null);
        out.addProperty("connected", player != null && minecraft.level != null && minecraft.getConnection() != null);
        Screen screen = minecraft.gui.screen();
        out.addProperty("screenClass", screen != null ? screen.getClass().getName() : "none");
        return out;
    }

    private JsonObject stateObject() {
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        JsonObject out = new JsonObject();
        boolean connected = player != null && minecraft.level != null && minecraft.getConnection() != null;
        out.addProperty("connected", connected);

        if (player == null) {
            out.addProperty("playerName", (String) null);
            out.addProperty("uuid", (String) null);
            out.addProperty("hp", 0);
            out.addProperty("maxHp", 0);
            out.addProperty("food", 0);
            out.addProperty("gamemode", "unknown");
            out.add("pos", new JsonArray());
            out.addProperty("yaw", 0);
            out.addProperty("pitch", 0);
            out.addProperty("selectedSlot", 0);
            out.add("inventory", new JsonArray());
        } else {
            out.addProperty("playerName", player.getName().getString());
            out.addProperty("uuid", player.getUUID().toString());
            out.addProperty("hp", player.getHealth());
            out.addProperty("maxHp", player.getMaxHealth());
            out.addProperty("food", player.getFoodData().getFoodLevel());
            out.addProperty("gamemode", minecraft.gameMode != null ? minecraft.gameMode.getPlayerMode().getName() : "unknown");

            JsonArray pos = new JsonArray();
            pos.add(player.getX());
            pos.add(player.getY());
            pos.add(player.getZ());
            out.add("pos", pos);
            out.addProperty("yaw", player.getYRot());
            out.addProperty("pitch", player.getXRot());

            Inventory inventory = player.getInventory();
            out.addProperty("selectedSlot", inventory.getSelectedSlot());
            out.add("inventory", inventoryArray(inventory));
        }

        out.add("screen", screenObject(minecraft));
        out.add("chat", chatArray());
        out.add("nearbyPlayers", nearbyPlayers(minecraft, player));
        out.add("lookingAt", lookingAtObject(minecraft));
        return out;
    }

    private static JsonObject lookingAtObject(Minecraft minecraft) {
        JsonObject out = new JsonObject();
        if (minecraft.hitResult instanceof BlockHitResult block && minecraft.level != null) {
            out.addProperty("type", "block");
            var pos = block.getBlockPos();
            out.addProperty("block",
                    BuiltInRegistries.BLOCK.getKey(minecraft.level.getBlockState(pos).getBlock()).toString());
            JsonArray arr = new JsonArray();
            arr.add(pos.getX());
            arr.add(pos.getY());
            arr.add(pos.getZ());
            out.add("pos", arr);
        } else if (minecraft.hitResult != null) {
            out.addProperty("type", minecraft.hitResult.getType().name().toLowerCase(Locale.ROOT));
        } else {
            out.addProperty("type", "none");
        }
        return out;
    }

    private static JsonArray inventoryArray(Inventory inventory) {
        JsonArray slots = new JsonArray();
        int capacity = inventory.getContainerSize();
        for (int i = 0; i < 41; i++) {
            if (i >= capacity) {
                break;
            }
            slots.add(itemObject(i, inventory.getItem(i)));
        }
        return slots;
    }

    private static JsonObject screenObject(Minecraft minecraft) {
        JsonObject out = new JsonObject();
        Screen screen = minecraft.gui.screen();
        out.addProperty("open", screen != null);
        if (screen == null) {
            out.addProperty("title", "");
            out.addProperty("className", "none");
            out.addProperty("containerId", -1);
            out.add("slots", new JsonArray());
            return out;
        }

        out.addProperty("title", screen.getTitle().getString());
        out.addProperty("className", screen.getClass().getName());
        JsonArray slots = new JsonArray();
        int containerId = -1;
        int menuSize = 0;
        ItemStack carried = ItemStack.EMPTY;
        if (screen instanceof AbstractContainerScreen<?> containerScreen) {
            AbstractContainerMenu menu = containerScreen.getMenu();
            containerId = menu.containerId;
            menuSize = menu.slots.size();
            carried = menu.getCarried();
            for (int i = 0; i < menu.slots.size(); i++) {
                Slot slot = menu.slots.get(i);
                slots.add(itemObject(i, slot.getItem()));
            }
        }
        out.addProperty("containerId", containerId);
        out.addProperty("menuSize", menuSize);
        // The carried ("cursor") stack is server-authoritative glass for dupe
        // checks: tests must be able to see whether an item is stuck on the
        // cursor after a close.
        out.add("carried", itemObject(-1, carried));
        out.add("slots", slots);
        return out;
    }

    private static JsonObject itemObject(int index, ItemStack stack) {
        JsonObject out = new JsonObject();
        out.addProperty("index", index);
        if (stack == null || stack.isEmpty()) {
            out.addProperty("item", "minecraft:air");
            out.addProperty("count", 0);
            out.addProperty("displayName", "");
            out.add("lore", new JsonArray());
            return out;
        }

        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        out.addProperty("item", id);
        out.addProperty("count", stack.getCount());
        out.addProperty("displayName", stack.getDisplayName().getString());
        JsonArray lore = new JsonArray();
        ItemLore itemLore = stack.get(DataComponents.LORE);
        if (itemLore != null) {
            for (Component line : itemLore.lines()) {
                lore.add(line.getString());
            }
        }
        out.add("lore", lore);
        return out;
    }

    private static JsonArray chatArray(ChatLog chat) {
        JsonArray out = new JsonArray();
        for (ChatLog.Line line : chat.snapshot()) {
            JsonObject entry = new JsonObject();
            entry.addProperty("time", line.time());
            entry.addProperty("type", line.type());
            entry.addProperty("text", line.text());
            if (line.command() != null) {
                entry.addProperty("command", line.command());
            }
            out.add(entry);
        }
        return out;
    }

    private JsonArray chatArray() {
        return chatArray(chat);
    }

    /** First run-command click event in a message tree, or null. */
    private static String clickCommand(Component component) {
        if (component == null) {
            return null;
        }
        String direct = commandOf(component.getStyle());
        if (direct != null) {
            return direct;
        }
        for (Component sibling : component.getSiblings()) {
            String nested = clickCommand(sibling);
            if (nested != null) {
                return nested;
            }
        }
        return null;
    }

    private static String commandOf(Style style) {
        if (style == null) {
            return null;
        }
        ClickEvent event = style.getClickEvent();
        if (event instanceof ClickEvent.RunCommand run) {
            return run.command();
        }
        return null;
    }

    private static JsonArray nearbyPlayers(Minecraft minecraft, LocalPlayer self) {
        JsonArray out = new JsonArray();
        if (minecraft.level == null || self == null) {
            return out;
        }
        List<? extends net.minecraft.client.player.AbstractClientPlayer> players = minecraft.level.players();
        for (var other : players) {
            if (other == self) {
                continue;
            }
            double dx = other.getX() - self.getX();
            double dy = other.getY() - self.getY();
            double dz = other.getZ() - self.getZ();
            JsonObject entry = new JsonObject();
            entry.addProperty("name", other.getName().getString());
            entry.addProperty("uuid", other.getUUID().toString());
            entry.addProperty("distance", Math.sqrt(dx * dx + dy * dy + dz * dz));
            out.add(entry);
        }
        return out;
    }

    // ------------------------------------------------------------------
    // /input tick driver
    // ------------------------------------------------------------------

    private void tickInputPlan(Minecraft minecraft) {
        InputPlan plan = inputPlan.get();
        if (plan == null) {
            return;
        }
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null) {
            releaseMovement(minecraft);
            inputPlan.compareAndSet(plan, null);
            return;
        }

        applyMovement(minecraft, plan);
        if (plan.yaw != null) {
            player.setYRot(plan.yaw);
        }
        if (plan.pitch != null) {
            player.setXRot(plan.pitch);
        }
        if (plan.slot >= 0 && plan.remaining == plan.ticks) {
            player.getInventory().setSelectedSlot(plan.slot);
            if (player.connection != null) {
                player.connection.send(new ServerboundSetCarriedItemPacket(plan.slot));
            }
        }
        if (plan.hold) {
            // Real held mouse button: needed for block breaking (mining
            // progress requires keyAttack.isDown() across ticks).
            minecraft.options.keyAttack.setDown(plan.attack);
            minecraft.options.keyUse.setDown(plan.use);
        } else {
            if (plan.attack) {
                KeyMapping.click(InputConstants.Type.MOUSE.getOrCreate(0));
            }
            if (plan.use) {
                KeyMapping.click(InputConstants.Type.MOUSE.getOrCreate(1));
            }
        }

        plan.remaining--;
        if (plan.remaining <= 0) {
            releaseMovement(minecraft);
            inputPlan.compareAndSet(plan, null);
        }
    }

    private static void applyMovement(Minecraft minecraft, InputPlan plan) {
        minecraft.options.keyUp.setDown(plan.forward);
        minecraft.options.keyDown.setDown(plan.back);
        minecraft.options.keyLeft.setDown(plan.left);
        minecraft.options.keyRight.setDown(plan.right);
        minecraft.options.keyJump.setDown(plan.jump);
        minecraft.options.keySprint.setDown(plan.sprint);
        minecraft.options.keyShift.setDown(plan.sneak);
    }

    private static void releaseMovement(Minecraft minecraft) {
        minecraft.options.keyUp.setDown(false);
        minecraft.options.keyDown.setDown(false);
        minecraft.options.keyLeft.setDown(false);
        minecraft.options.keyRight.setDown(false);
        minecraft.options.keyJump.setDown(false);
        minecraft.options.keySprint.setDown(false);
        minecraft.options.keyShift.setDown(false);
        minecraft.options.keyAttack.setDown(false);
        minecraft.options.keyUse.setDown(false);
    }

    private void tickBreakPlan(Minecraft minecraft) {
        BreakPlan plan = breakPlan.get();
        if (plan == null) {
            return;
        }
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.gameMode == null || minecraft.level == null) {
            breakPlan.compareAndSet(plan, null);
            return;
        }
        if (plan.remaining == plan.ticks) {
            minecraft.gameMode.startDestroyBlock(plan.pos, net.minecraft.core.Direction.UP);
        } else {
            minecraft.gameMode.continueDestroyBlock(plan.pos, net.minecraft.core.Direction.UP);
        }
        plan.remaining--;
        if (plan.remaining <= 0) {
            minecraft.gameMode.stopDestroyBlock();
            breakPlan.compareAndSet(plan, null);
        }
    }

    private static final class BreakPlan {
        final net.minecraft.core.BlockPos pos;
        final int ticks;
        int remaining;

        BreakPlan(net.minecraft.core.BlockPos pos, int ticks) {
            this.pos = pos;
            this.ticks = ticks;
            this.remaining = ticks;
        }
    }

    private static final class InputPlan {
        boolean forward;
        boolean back;
        boolean left;
        boolean right;
        boolean jump;
        boolean sprint;
        boolean sneak;
        boolean attack;
        boolean use;
        boolean hold;
        Float yaw;
        Float pitch;
        int slot = -1;
        int ticks = 1;
        int remaining = 1;
    }

    // ------------------------------------------------------------------
    // Client-thread marshalling + JSON plumbing
    // ------------------------------------------------------------------

    private static LocalPlayer requirePlayer() {
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        if (player == null) {
            throw new IllegalStateException("no client player (not in a world)");
        }
        return player;
    }

    private static <T> T onClient(Supplier<T> supplier) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            throw new IllegalStateException("Minecraft is not initialised yet");
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        minecraft.execute(() -> {
            try {
                future.complete(supplier.get());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        try {
            return future.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new ClientTimeoutException("client render thread did not answer within " + TIMEOUT_MS + "ms");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new RuntimeException(cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("interrupted while waiting for the client thread", e);
        }
    }

    private static final class ClientTimeoutException extends RuntimeException {
        ClientTimeoutException(String message) {
            super(message);
        }
    }

    @FunctionalInterface
    private interface ThrowingHandler {
        void handle(HttpExchange exchange) throws Exception;
    }

    private static HttpHandler guard(ThrowingHandler handler) {
        return exchange -> {
            try {
                handler.handle(exchange);
            } catch (ClientTimeoutException e) {
                sendError(exchange, 504, e.getMessage());
            } catch (IllegalArgumentException e) {
                sendError(exchange, 400, e.getMessage());
            } catch (Throwable t) {
                sendError(exchange, 500, t.getClass().getSimpleName() + ": " + t.getMessage());
            } finally {
                exchange.close();
            }
        };
    }

    private static void sendError(HttpExchange exchange, int status, String message) {
        try {
            JsonObject out = new JsonObject();
            out.addProperty("ok", false);
            out.addProperty("error", message != null ? message : "unknown error");
            sendJson(exchange, status, out);
        } catch (IOException ignored) {
            // The connection is already gone; nothing useful to do.
        }
    }

    private static void sendJson(HttpExchange exchange, int status, JsonObject body) throws IOException {
        byte[] bytes = GSON.toJson(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream stream = exchange.getResponseBody()) {
            stream.write(bytes);
        }
    }

    private static JsonObject readJson(HttpExchange exchange) throws IOException {
        byte[] bytes = exchange.getRequestBody().readAllBytes();
        if (bytes.length == 0) {
            return new JsonObject();
        }
        String text = new String(bytes, StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) {
            return new JsonObject();
        }
        JsonElement parsed = JsonParser.parseString(text);
        if (!parsed.isJsonObject()) {
            throw new IllegalArgumentException("request body must be a JSON object");
        }
        return parsed.getAsJsonObject();
    }

    private static String queryParam(String rawQuery, String key) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return null;
        }
        for (String pair : rawQuery.split("&")) {
            int equals = pair.indexOf('=');
            String name = equals >= 0 ? pair.substring(0, equals) : pair;
            if (!name.equals(key)) {
                continue;
            }
            String value = equals >= 0 ? pair.substring(equals + 1) : "";
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        }
        return null;
    }

    private static boolean booleanOr(JsonObject object, String key, boolean fallback) {
        JsonElement element = object.get(key);
        if (element == null || element.isJsonNull()) {
            return fallback;
        }
        return element.getAsBoolean();
    }

    private static int intOr(JsonObject object, String key, int fallback) {
        JsonElement element = object.get(key);
        if (element == null || element.isJsonNull()) {
            return fallback;
        }
        return element.getAsInt();
    }

    private static String stringOr(JsonObject object, String key, String fallback) {
        JsonElement element = object.get(key);
        if (element == null || element.isJsonNull()) {
            return fallback;
        }
        return element.getAsString();
    }
}
