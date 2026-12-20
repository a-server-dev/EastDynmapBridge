package com.eastcompany.eastdynmapbridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.dynmap.DynmapCommonAPI;
import org.dynmap.DynmapWebChatEvent;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Supplier;

/**
 * Dynmap の Web チャット欄での発言をためておき、Velocity の LunaChatWebhook が /webchat に取りに来たら渡す。
 * LunaChatWebhook が Velocity にいる全員にふつうのメッセージとして流すので、全サーバーに届く（LunaChat は通さない）。
 *
 * 新しいポートは使わず、/chat・/players と同じ口（8592 番）で渡す。
 * Velocity が止まっている間の発言が、あとからまとめて流れないよう、古いものは捨てる。
 */
final class WebChatForwarder implements Listener {

    /** これより古い発言は渡さない */
    private static final long MAX_AGE_MS = 30_000;
    /** ためておく上限（あふれたら古いものから捨てる） */
    private static final int MAX_QUEUE = 100;

    private record Entry(String name, String message, long time) {
    }

    private final Deque<Entry> queue = new ArrayDeque<>();
    private final Supplier<DynmapCommonAPI> dynmap;

    WebChatForwarder(Supplier<DynmapCommonAPI> dynmap) {
        this.dynmap = dynmap;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onWebChat(DynmapWebChatEvent event) {
        // ほかのプラグイン（LunaChat の Dynmap 連携など）が先に扱っていたら何もしない（二重に流さない）
        if (event.isProcessed()) {
            return;
        }
        String message = event.getMessage();
        if (message == null || message.isBlank()) {
            return;
        }
        String name = event.getName() == null ? "" : event.getName();
        // Dynmap のもとの動き（このサーバーにだけ「[WEB] …」と流す）を止める。ゲームには Velocity から全員に流す。
        // これを止めると Web の画面にも出なくなるので、Web の画面にはここで出す
        event.setProcessed();
        DynmapCommonAPI api = dynmap.get();
        if (api != null) {
            api.sendBroadcastToWeb(name.isBlank() ? null : name, message);
        }
        synchronized (queue) {
            if (queue.size() >= MAX_QUEUE) {
                queue.pollFirst();
            }
            queue.addLast(new Entry(name, message, System.currentTimeMillis()));
        }
    }

    /** /webchat に取りに来たとき（HTTP のスレッド）。ためていた発言を渡して空にする */
    JsonObject take() {
        long now = System.currentTimeMillis();
        JsonArray arr = new JsonArray();
        synchronized (queue) {
            for (Entry e : queue) {
                if (now - e.time() <= MAX_AGE_MS) {
                    JsonObject o = new JsonObject();
                    o.addProperty("name", e.name());
                    o.addProperty("message", e.message());
                    o.addProperty("time", e.time());
                    arr.add(o);
                }
            }
            queue.clear();
        }
        JsonObject json = new JsonObject();
        json.add("messages", arr);
        return json;
    }
}
