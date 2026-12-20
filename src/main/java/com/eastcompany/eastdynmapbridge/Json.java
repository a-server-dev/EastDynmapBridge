package com.eastcompany.eastdynmapbridge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** 届いた JSON を、型が違っても例外を出さずに読む */
final class Json {

    private Json() {
    }

    static boolean bool(JsonObject json, String key) {
        JsonElement el = json.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean() && el.getAsBoolean();
    }

    static String str(JsonObject json, String key) {
        JsonElement el = json.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsString() : null;
    }

    static long num(JsonObject json, String key, long def) {
        JsonElement el = json.get(key);
        if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
            try {
                return el.getAsLong();
            } catch (NumberFormatException e) {
                return def;
            }
        }
        return def;
    }
}
