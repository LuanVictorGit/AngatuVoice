package br.com.angatusistemas.voicerelay.entities;

import br.com.angatusistemas.lib.database.Saveable;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

/**
 * A server people create inside Angatu Voice (a "space"): its identity, invite, text and voice channels and roles.
 * Members are separate rows, so the space itself stays small however many people join.
 *
 * @author Angatu Sistemas
 */
@Getter
@Setter
public final class Space extends Saveable {

    private String id;
    private String name;
    private String description;
    private String owner;
    private String icon;
    private String banner;
    private String invite;
    private long createdAt;
    private int defaultPermissions;
    private List<Channel> channels;
    private List<Role> roles;

    public List<Channel> getChannels() {
        return channels == null ? List.of() : channels;
    }

    public List<Role> getRoles() {
        return roles == null ? List.of() : roles;
    }

    public Channel channel(String channelId) {
        for (Channel channel : getChannels()) {
            if (channel.id().equals(channelId)) {
                return channel;
            }
        }
        return null;
    }

    public Role role(String roleId) {
        for (Role role : getRoles()) {
            if (role.id().equals(roleId)) {
                return role;
            }
        }
        return null;
    }

    // A channel's position is its place in the list the app shows, from 0 down.
    public record Channel(String id, String name, String type, String category, String topic, boolean readOnly, int position) {

        public static final String TEXT = "text";
        public static final String VOICE = "voice";

        public boolean voice() {
            return VOICE.equals(type);
        }

        public Channel at(int index) {
            return new Channel(id, name, type, category, topic, readOnly, index);
        }
    }

    // A role's position is its height: the larger, the more it outranks.
    public record Role(String id, String name, String color, int permissions, int position) {

        public Role at(int height) {
            return new Role(id, name, color, permissions, height);
        }
    }
}
