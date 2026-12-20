package com.eastcompany.eastdynmapbridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import org.dynmap.DynmapCommonAPI;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * ほかのサーバーにいる人を、Dynmap の Web のプレイヤー一覧に出す。
 *
 * Dynmap の API にはプレイヤーを足す機能が無いので、Dynmap の web フォルダーに
 * <ul>
 *   <li>eastdynmapbridge/remoteplayers.json … 今ほかのサーバーにいる人</li>
 *   <li>js/remoteplayers.js           … それを読んで一覧に並べる Web の部品</li>
 * </ul>
 * を置く。部品を使うには、Dynmap の configuration.txt の components に
 * {@code - class: org.dynmap.ClientComponent / type: remoteplayers} を足す。
 *
 * 古い一覧が残らないようにしていること:
 * <ul>
 *   <li>Velocity が止まるとき … LunaChatWebhook が空の一覧（shutdown: true）を送ってくる</li>
 *   <li>Velocity が落ちた・つながらない … interval の 3 倍（最低 60 秒）届かなければ空にする</li>
 *   <li>このサーバーが止まるとき … {@link #stop()} で空にする</li>
 *   <li>このサーバーが落ちた … JSON の updated が古くなるので、Web の部品が表示をやめる</li>
 *   <li>ほかのサーバーが止まった … 人が移る・抜けると LunaChatWebhook が送り直す（30 秒ごとの全員分でも直る）</li>
 * </ul>
 */
final class RemotePlayers {

    /** 受け取る人数の上限 */
    private static final int MAX_PLAYERS = 2000;
    /** 届かなくなってから一覧を捨てるまでの最短時間 */
    private static final long MIN_TTL_MS = 60_000;

    private record Entry(String name, String server) {
    }

    /** 最後に Velocity から届いた一覧と、その時刻 */
    private record Snapshot(List<Entry> players, long receivedAt, long ttlMs) {
    }

    private final JavaPlugin plugin;
    private final Path jsonFile;
    private final Path jsFile;
    private final Supplier<DynmapCommonAPI> dynmap;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> new Thread(r, "EastDynmapBridge-writer"));

    private volatile Snapshot snapshot = new Snapshot(List.of(), 0, MIN_TTL_MS);
    private volatile boolean writeFailing;

    RemotePlayers(JavaPlugin plugin, Path webDir, Supplier<DynmapCommonAPI> dynmap) {
        this.plugin = plugin;
        this.jsonFile = webDir.resolve("eastdynmapbridge").resolve("remoteplayers.json");
        this.jsFile = webDir.resolve("js").resolve("remoteplayers.js");
        this.dynmap = dynmap;
    }

    /** JS を置き、前に落ちたときの古い一覧を空にする */
    void start() {
        installJs();
        write(List.of());
        Path config = jsFile.getParent().getParent().getParent().resolve("configuration.txt");
        try {
            if (Files.exists(config) && !Files.readString(config, StandardCharsets.UTF_8).contains("type: remoteplayers")) {
                plugin.getLogger().warning("Dynmap の configuration.txt の components に、"
                        + "「- class: org.dynmap.ClientComponent」「type: remoteplayers」が無いので、"
                        + "ほかのサーバーの人はプレイヤー一覧に出ません");
            }
        } catch (IOException ignored) {
            // 確かめられないだけなので、気にしない
        }
    }

    /** このサーバーが止まるとき。空にしてから終わる（メインスレッドでそのまま書く） */
    void stop() {
        writer.shutdown();
        try {
            writer.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        writeNow(List.of());
    }

    /** LunaChatWebhook から一覧が届いた（HTTP のスレッド） */
    void update(JsonObject json) {
        long interval = Math.max(1, Json.num(json, "interval", 30));
        long ttl = Math.max(MIN_TTL_MS, interval * 3_000);
        List<Entry> list = new ArrayList<>();
        if (!Json.bool(json, "shutdown")) {
            JsonElement el = json.get("players");
            if (el != null && el.isJsonArray()) {
                JsonArray arr = el.getAsJsonArray();
                for (int i = 0; i < arr.size() && list.size() < MAX_PLAYERS; i++) {
                    if (!arr.get(i).isJsonObject()) {
                        continue;
                    }
                    JsonObject o = arr.get(i).getAsJsonObject();
                    String name = clean(Json.str(o, "name"), 32);
                    String server = clean(Json.str(o, "server"), 64);
                    if (name != null && server != null) {
                        list.add(new Entry(name, server));
                    }
                }
            }
        }
        snapshot = new Snapshot(List.copyOf(list), System.currentTimeMillis(), ttl);
        // すぐ反映したいので、次の tick を待たずに書く
        Bukkit.getScheduler().runTask(plugin, this::tick);
    }

    /** 今の一覧を書き出す（メインスレッド） */
    void tick() {
        if (writer.isShutdown()) {
            return;
        }
        Snapshot s = snapshot;
        List<Entry> show = new ArrayList<>();
        DynmapCommonAPI api = dynmap.get();
        boolean stale = System.currentTimeMillis() - s.receivedAt() > s.ttlMs();
        // Dynmap がプレイヤーの情報を隠す設定なら、こちらも出さない
        boolean protectedInfo = api != null && api.testIfPlayerInfoProtected();
        if (!stale && !protectedInfo) {
            for (Entry e : s.players()) {
                // このサーバーにいる人は Dynmap が自分で出すので外す
                if (Bukkit.getPlayerExact(e.name()) == null) {
                    show.add(e);
                }
            }
        }
        write(show);
    }

    private void write(List<Entry> players) {
        List<Entry> copy = List.copyOf(players);
        try {
            writer.execute(() -> writeNow(copy));
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // 止まるところ
        }
    }

    private void writeNow(List<Entry> players) {
        JsonArray arr = new JsonArray();
        for (Entry e : players) {
            JsonObject o = new JsonObject();
            o.addProperty("name", e.name());
            o.addProperty("server", e.server());
            arr.add(o);
        }
        JsonObject json = new JsonObject();
        json.addProperty("updated", System.currentTimeMillis());
        // Web の部品は、updated がこれより古ければ表示をやめる（このサーバーが落ちたとき用）
        json.addProperty("ttl", 30_000);
        json.add("players", arr);
        try {
            Files.createDirectories(jsonFile.getParent());
            Path tmp = jsonFile.resolveSibling(jsonFile.getFileName() + ".tmp");
            Files.writeString(tmp, json.toString(), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, jsonFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, jsonFile, StandardCopyOption.REPLACE_EXISTING);
            }
            if (writeFailing) {
                writeFailing = false;
                plugin.getLogger().info("プレイヤー一覧をまた書けるようになりました");
            }
        } catch (IOException e) {
            if (!writeFailing) {
                writeFailing = true;
                plugin.getLogger().warning("プレイヤー一覧を書けませんでした（" + jsonFile + "）: " + e);
            }
        }
    }

    /** Dynmap を入れ直すと消えることがあるので、起動のたびに置き直す */
    private void installJs() {
        try (InputStream in = plugin.getResource("web/remoteplayers.js")) {
            if (in == null) {
                plugin.getLogger().warning("remoteplayers.js が jar に入っていません");
                return;
            }
            byte[] data = in.readAllBytes();
            Files.createDirectories(jsFile.getParent());
            if (!Files.exists(jsFile) || !java.util.Arrays.equals(Files.readAllBytes(jsFile), data)) {
                Files.write(jsFile, data);
            }
        } catch (IOException e) {
            plugin.getLogger().warning("remoteplayers.js を置けませんでした（" + jsFile + "）: " + e);
        }
    }

    /** 制御文字を除き、長すぎるものは捨てる */
    private static String clean(String s, int max) {
        if (s == null) {
            return null;
        }
        String t = s.replaceAll("\\p{Cntrl}", "").trim();
        return t.isEmpty() || t.length() > max ? null : t;
    }
}
