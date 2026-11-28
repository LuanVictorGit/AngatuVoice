package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.Space;
import br.com.angatusistemas.voicerelay.utils.Fields;
import br.com.angatusistemas.voicerelay.utils.Ids;
import br.com.angatusistemas.voicerelay.utils.Permissions;
import br.com.angatusistemas.voicerelay.utils.TextRules;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The text and voice channels of a space, managed by whoever holds the permission. A channel's id is also the id of its
 * chat, so deleting a channel deletes its messages and files.
 *
 * @author Angatu Sistemas
 */
public final class ChannelService {

    private static final int MAX_CHANNELS = 50;
    private static final int MAX_NAME = 32;
    private static final int MAX_CATEGORY = 32;
    private static final int MAX_TOPIC = 200;
    private static final String BAD_NAME = "Dê um nome ao canal, com até 32 caracteres.";
    private static final String UNKNOWN = "Canal não encontrado.";

    private ChannelService() {
    }

    static JsonObject handle(Session session, String type, JsonObject frame) {
        return switch (type) {
            case "channel.create" -> create(session, frame);
            case "channel.update" -> update(session, frame);
            case "channel.delete" -> delete(session, frame);
            case "channel.reorder" -> reorder(session, frame);
            default -> throw new Refusal("Este pedido não existe.");
        };
    }

    static Space.Channel fresh(String name, String type, int position) {
        return new Space.Channel(newId(), name, type, "", "", false, position);
    }

    private static String newId() {
        return "c_" + Ids.randomHex(8);
    }

    private static JsonObject create(Session session, JsonObject frame) {
        AdminService.requireNotMuted(session.id);
        String name = SpaceService.title(Fields.text(frame, "name"), MAX_NAME, BAD_NAME);
        String type = Fields.text(frame, "type");
        if (!Space.Channel.TEXT.equals(type) && !Space.Channel.VOICE.equals(type)) {
            throw new Refusal("O canal precisa ser de texto ou de voz.");
        }
        String category = category(Fields.text(frame, "category"));
        String topic = topic(Fields.text(frame, "topic"));
        boolean readOnly = Fields.flag(frame, "readOnly");
        return manage(session, frame, space -> {
            if (space.getChannels().size() >= MAX_CHANNELS) {
                throw new Refusal("Este servidor já tem 50 canais.");
            }
            List<Space.Channel> channels = new ArrayList<>(space.getChannels());
            Space.Channel channel = new Space.Channel(newId(), name, type, category, topic, readOnly, channels.size());
            channels.add(channel);
            space.setChannels(channels);
            AuditLog.record(session.id, "channel.create", channel.id(), name, space.getId());
        });
    }

    private static JsonObject update(Session session, JsonObject frame) {
        AdminService.requireNotMuted(session.id);
        String id = Fields.text(frame, "channel");
        Optional<String> name = Fields.optionalText(frame, "name").map(raw -> SpaceService.title(raw, MAX_NAME, BAD_NAME));
        Optional<String> category = Fields.optionalText(frame, "category").map(ChannelService::category);
        Optional<String> topic = Fields.optionalText(frame, "topic").map(ChannelService::topic);
        Optional<Boolean> readOnly = Fields.optionalFlag(frame, "readOnly");
        return manage(session, frame, space -> {
            Space.Channel old = existing(space, id);
            Space.Channel changed = new Space.Channel(id, name.orElse(old.name()), old.type(), category.orElse(old.category()),
                    topic.orElse(old.topic()), readOnly.orElse(old.readOnly()),
                    old.position());
            space.setChannels(space.getChannels().stream().map(c -> c.id().equals(id) ? changed : c).toList());
            AuditLog.record(session.id, "channel.update", id, changed.name(), space.getId());
        });
    }

    private static JsonObject delete(Session session, JsonObject frame) {
        String id = Fields.text(frame, "channel");
        JsonObject answer = manage(session, frame, space -> {
            Space.Channel old = existing(space, id);
            List<Space.Channel> left = new ArrayList<>(space.getChannels());
            left.remove(old);
            if (left.stream().allMatch(Space.Channel::voice)) {
                throw new Refusal("O servidor precisa de pelo menos um canal de texto.");
            }
            space.setChannels(numbered(left));
            AuditLog.record(session.id, "channel.delete", id, old.name(), space.getId());
        });
        // Only now: the channel is gone, so nothing new can arrive while its history is removed.
        MessageStore.purge(List.of(id));
        return answer;
    }

    private static JsonObject reorder(Session session, JsonObject frame) {
        List<String> order = Fields.strings(frame, "channels", MAX_CHANNELS);
        return manage(session, frame, space -> {
            List<Space.Channel> channels = new ArrayList<>(order.size());
            for (String id : order) {
                channels.add(existing(space, id));
            }
            if (channels.size() != space.getChannels().size()) {
                throw new Refusal("Envie a lista com todos os canais, na nova ordem.");
            }
            space.setChannels(numbered(channels));
            AuditLog.record(session.id, "channel.reorder", space.getId(), "", space.getId());
        });
    }

    private static JsonObject manage(Session session, JsonObject frame, Consumer<Space> change) {
        String spaceId = Fields.text(frame, "space");
        Saveable.transaction(() -> {
            Space space = SpaceAccess.require(session.id, spaceId, Permissions.MANAGE_CHANNELS).space();
            change.accept(space);
            space.save();
        });
        SpaceSync.changed(spaceId, false);
        JsonObject answer = new JsonObject();
        answer.add("space", SpaceViews.of(SpaceAccess.require(session.id, spaceId)));
        return answer;
    }

    private static Space.Channel existing(Space space, String id) {
        Space.Channel channel = space.channel(id);
        if (channel == null) {
            throw new Refusal(UNKNOWN);
        }
        return channel;
    }

    private static List<Space.Channel> numbered(List<Space.Channel> channels) {
        List<Space.Channel> numbered = new ArrayList<>(channels.size());
        for (Space.Channel channel : channels) {
            numbered.add(channel.at(numbered.size()));
        }
        return numbered;
    }

    private static String category(String raw) {
        String category = TextRules.line(raw);
        if (category.length() > MAX_CATEGORY) {
            throw new Refusal("A categoria pode ter até 32 caracteres.");
        }
        return category;
    }

    private static String topic(String raw) {
        String topic = TextRules.line(raw);
        if (topic.length() > MAX_TOPIC) {
            throw new Refusal("O assunto do canal pode ter até 200 caracteres.");
        }
        return topic;
    }
}
