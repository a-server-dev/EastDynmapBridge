package com.eastcompany.eastdynmapbridge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.dynmap.DynmapCommonAPI;
import org.dynmap.DynmapCommonAPIListener;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * LunaChatWebhook（Velocity）が POST してくる JSON を受けて、Dynmap に出す。
 * <ul>
 *   <li>/chat    LunaChat の全体チャンネルの発言だけを Dynmap の Web チャットに出す</li>
 *   <li>/players ほかのサーバーにいる人を、Dynmap の Web のプレイヤー一覧に出す（{@link RemotePlayers}）</li>
 *   <li>/webchat Web チャット欄での発言を、LunaChatWebhook が取りに来たら渡す（{@link WebChatForwarder}）</li>
 * </ul>
 * LunaChat の動きには手を出さない。受け取るだけ。
 */
public final class EastDynmapBridge extends JavaPlugin {

    /** 受け取る本文の上限（これより大きいものは捨てる） */
    private static final int MAX_BODY = 256 * 1024;

    private HttpServer server;
    private ExecutorService executor;
    private DynmapCommonAPIListener dynmapListener;
    private volatile DynmapCommonAPI dynmap;
    private byte[] expectedAuth = new byte[0];
    private RemotePlayers remotePlayers;
    private WebChatForwarder webChat;
    private BukkitTask remotePlayersTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        String bind = getConfig().getString("bind", "127.0.0.1");
        int port = getConfig().getInt("port", 8592);
        String token = getConfig().getString("token", "").trim();
        expectedAuth = token.isEmpty() ? new byte[0] : ("Bearer " + token).getBytes(StandardCharsets.UTF_8);

        if (getServer().getPluginManager().getPlugin("dynmap") == null) {
            getLogger().warning("Dynmap が見つからないので、何もしません");
            return;
        }
        dynmapListener = new DynmapCommonAPIListener() {
            @Override
            public void apiEnabled(DynmapCommonAPI api) {
                dynmap = api;
                getLogger().info("Dynmap と連携しました");
            }

            @Override
            public void apiDisabled(DynmapCommonAPI api) {
                dynmap = null;
            }
        };
        DynmapCommonAPIListener.register(dynmapListener);

        if (getConfig().getBoolean("webchat-to-global", true)) {
            webChat = new WebChatForwarder(() -> dynmap);
            getServer().getPluginManager().registerEvents(webChat, this);
        }

        // ほかのサーバーのプレイヤー一覧（Dynmap の web フォルダーに JSON と JS を置く）
        String webDirSetting = getConfig().getString("dynmap-web-dir", "").trim();
        Path webDir = webDirSetting.isEmpty()
                ? getDataFolder().toPath().getParent().resolve("dynmap").resolve("web")
                : getServer().getWorldContainer().toPath().resolve(webDirSetting);
        remotePlayers = new RemotePlayers(this, webDir, () -> dynmap);
        remotePlayers.start();
        // 5 秒ごとに書き直す。このサーバーに来た人を外すのと、Velocity から届かなくなった古い一覧を捨てるため
        remotePlayersTask = getServer().getScheduler().runTaskTimer(this, remotePlayers::tick, 20L, 100L);

        try {
            server = HttpServer.create(new InetSocketAddress(bind, port), 0);
        } catch (IOException e) {
            getLogger().severe("http://" + bind + ":" + port + " で待ち受けられませんでした: " + e);
            return;
        }
        executor = Executors.newSingleThreadExecutor(r -> new Thread(r, "EastDynmapBridge-http"));
        server.setExecutor(executor);
        server.createContext("/chat", ex -> handle(ex, this::postToDynmap));
        server.createContext("/players", ex -> handle(ex, remotePlayers::update));
        if (webChat != null) {
            server.createContext("/webchat", this::handleWebChat);
        }
        server.start();
        getLogger().info("LunaChatWebhook からの受信待ち: http://" + bind + ":" + port + "/chat, /players"
                + (webChat != null ? ", /webchat" : ""));
    }

    @Override
    public void onDisable() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        if (remotePlayersTask != null) {
            remotePlayersTask.cancel();
            remotePlayersTask = null;
        }
        if (remotePlayers != null) {
            // このサーバーが止まったら、Web に古い一覧が残らないよう空にする
            remotePlayers.stop();
            remotePlayers = null;
        }
        if (dynmapListener != null) {
            DynmapCommonAPIListener.unregister(dynmapListener);
            dynmapListener = null;
        }
        webChat = null;
        dynmap = null;
    }

    /** POST で、正しい token が付いているか。だめなら返事を返して false */
    private boolean accept(HttpExchange ex) throws IOException {
        if (!"POST".equals(ex.getRequestMethod())) {
            ex.sendResponseHeaders(405, -1);
            return false;
        }
        if (expectedAuth.length > 0) {
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            byte[] given = auth == null ? new byte[0] : auth.trim().getBytes(StandardCharsets.UTF_8);
            if (!MessageDigest.isEqual(given, expectedAuth)) {
                ex.sendResponseHeaders(401, -1);
                return false;
            }
        }
        return true;
    }

    /** LunaChatWebhook が Web チャットの発言を取りに来た。ためていた分を返す */
    private void handleWebChat(HttpExchange ex) throws IOException {
        try (ex) {
            if (!accept(ex)) {
                return;
            }
            ex.getRequestBody().readNBytes(MAX_BODY);
            byte[] out = webChat.take().toString().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
        }
    }

    private void handle(HttpExchange ex, Consumer<JsonObject> action) throws IOException {
        try (ex) {
            if (!accept(ex)) {
                return;
            }
            byte[] body;
            try (InputStream in = ex.getRequestBody()) {
                body = in.readNBytes(MAX_BODY + 1);
            }
            if (body.length > MAX_BODY) {
                ex.sendResponseHeaders(413, -1);
                return;
            }
            JsonObject json;
            try {
                JsonElement el = JsonParser.parseString(new String(body, StandardCharsets.UTF_8));
                json = el.getAsJsonObject();
            } catch (RuntimeException e) {
                ex.sendResponseHeaders(400, -1);
                return;
            }
            // 受け取れたことだけ返す。どう使うかは中身しだい
            ex.sendResponseHeaders(204, -1);
            action.accept(json);
        }
    }

    /** 全体チャンネルの発言で、止められていないものだけを Dynmap に出す */
    private void postToDynmap(JsonObject json) {
        if (!Json.bool(json, "global") || Json.bool(json, "cancelled")) {
            return;
        }
        String player = Json.str(json, "player");
        String message = Json.str(json, "message");
        if (player == null || player.isEmpty() || message == null || message.isEmpty()) {
            return;
        }
        // Dynmap にはメインスレッドから渡す
        getServer().getScheduler().runTask(this, () -> {
            DynmapCommonAPI api = dynmap;
            if (api != null) {
                // 引数は（プレイヤー ID, 表示名, 本文）
                api.postPlayerMessageToWeb(player, player, message);
            }
        });
    }
}
