package br.com.angatusistemas.voicerelay.entities;

import br.com.angatusistemas.lib.database.Saveable;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

/**
 * One person in one space: their roles, nickname and how long they are silenced there. The id is the space and the
 * person joined by a bar.
 *
 * @author Angatu Sistemas
 */
@Getter
@Setter
public final class SpaceMember extends Saveable {

    private String id;
    private String space;
    private String person;
    private List<String> roles;
    private String nick;
    private long joinedAt;
    private long mutedUntil;

    public List<String> getRoles() {
        return roles == null ? List.of() : roles;
    }

    public static String key(String space, String person) {
        return space + "|" + person;
    }
}
