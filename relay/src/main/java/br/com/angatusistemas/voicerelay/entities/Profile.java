package br.com.angatusistemas.voicerelay.entities;

import br.com.angatusistemas.lib.database.Saveable;
import lombok.Getter;
import lombok.Setter;

/**
 * What a person chose to show about themselves, and when the server last saw them in plain sight. The id is the person's
 * own id; the folded name is kept for searching without accents or capitals.
 *
 * @author Angatu Sistemas
 */
@Getter
@Setter
public final class Profile extends Saveable {

    public static final String ONLINE = "online";
    public static final String INVISIBLE = "invisible";
    public static final String OFFLINE = "offline";

    private String id;
    private String name;
    private String searchName;
    private String bio;
    private String statusText;
    private String status;
    private String accent;
    private String avatar;
    private String banner;
    private long updatedAt;
    private long lastSeen;
    private long firstSeen;

    public String getStatus() {
        return status == null ? ONLINE : status;
    }

    public boolean hidden() {
        return INVISIBLE.equals(status);
    }
}
