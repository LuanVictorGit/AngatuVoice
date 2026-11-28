package br.com.angatusistemas.voice.services;

import br.com.angatusistemas.voice.utils.Json;
import com.google.gson.JsonObject;

/**
 * What the connected server told about itself and about this person: whether it knows spaces and profiles at all, its
 * public settings and the person's own profile. Held in memory and kept while the connection is down.
 *
 * @author Angatu Sistemas
 */
public final class ServerInfo {

    private static volatile boolean modern;
    private static volatile JsonObject profile;
    private static volatile JsonObject settings;

    private ServerInfo() {
    }

    // An older server says nothing about spaces in its welcome and ignores the requests about them without answering.
    public static boolean modern() {
        return modern;
    }

    public static JsonObject profile() {
        return profile;
    }

    public static JsonObject settings() {
        return settings;
    }

    // An older server never answers requests about spaces: saying so at once beats waiting for the answer.
    static void requireModern() {
        if (!modern) {
            throw new PeerNetwork.Refused("Este pedido não existe.");
        }
    }

    static boolean doNotDisturb() {
        return "dnd".equals(Json.text(profile, "status"));
    }

    static boolean invisible() {
        return "invisible".equals(Json.text(profile, "status"));
    }

    static void welcome(JsonObject welcome) {
        modern = welcome.has("spaces") && welcome.get("spaces").isJsonArray();
        profile = modern ? Json.object(welcome, "profile") : null;
        settings = modern ? Json.object(welcome, "server") : null;
    }

    static void ownProfile(JsonObject own) {
        profile = own;
    }

    static void settings(JsonObject changed) {
        settings = changed;
    }

    // The server announces a new name to everyone else, never back to whoever chose it.
    static synchronized void renamed(String name) {
        JsonObject current = profile;
        if (current != null) {
            JsonObject changed = current.deepCopy();
            changed.addProperty("name", name);
            profile = changed;
        }
    }
}
