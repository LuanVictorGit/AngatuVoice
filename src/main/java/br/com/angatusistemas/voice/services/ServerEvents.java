package br.com.angatusistemas.voice.services;

import br.com.angatusistemas.voice.utils.Json;
import com.google.gson.JsonObject;
import java.util.Map;

/**
 * What the server spreads about spaces, profiles, its settings and reports: applied to what this app holds before the
 * interface hears of it, in the order the frames arrive, so the interface never reads an older state than the event.
 *
 * @author Angatu Sistemas
 */
final class ServerEvents {

    private ServerEvents() {
    }

    static boolean handle(String type, JsonObject frame) {
        switch (type) {
            case "space.update" -> spaceUpdated(Json.object(frame, "space"));
            case "space.remove" -> spaceRemoved(Json.text(frame, "id"), Json.text(frame, "reason"));
            case "space.members" -> {
                String space = Json.text(frame, "space");
                LiveHub.emit("space.members", Map.of("space", space));
                VoiceAccess.verify(space);
            }
            case "profile.update" -> profileUpdated(Json.object(frame, "profile"));
            case "server.settings" -> {
                JsonObject settings = Json.object(frame, "settings");
                if (settings != null) {
                    ServerInfo.settings(settings);
                    LiveHub.emit("server.settings", settings);
                }
            }
            case "admin.report" -> {
                JsonObject report = Json.object(frame, "report");
                if (report != null) {
                    LiveHub.emit("admin.report", Map.of("report", ChatService.reportForInterface(report),
                            "openReports", Json.number(frame, "openReports")));
                }
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    private static void spaceUpdated(JsonObject view) {
        if (view == null) {
            return;
        }
        SpaceDirectory.put(view).ifPresent(gone -> {
            ChatService.forget(gone);
            PeerNetwork.reconcileChannelCalls();
            LiveHub.emit("space.update", view);
            VoiceAccess.verify(Json.text(view, "id"));
        });
    }

    // A deleted space brings no presence frames with it: its id is taken off everyone here.
    private static void spaceRemoved(String id, String reason) {
        ChatService.forget(SpaceDirectory.remove(id));
        PeerNetwork.spaceGone(id);
        LiveHub.emit("space.remove", Map.of("id", id, "reason", reason));
    }

    private static void profileUpdated(JsonObject profile) {
        if (profile == null) {
            return;
        }
        if (PeerNetwork.me().id().equals(Json.text(profile, "id"))) {
            boolean quiet = ServerInfo.doNotDisturb();
            ServerInfo.ownProfile(profile);
            // Others see nothing from someone invisible, so a call cannot go on that way.
            if (ServerInfo.invisible()) {
                PeerNetwork.leaveAllCalls("invisible");
            }
            if (quiet != ServerInfo.doNotDisturb()) {
                PeerNetwork.refreshRinging();
            }
        }
        LiveHub.emit("profile.update", profile);
    }
}
