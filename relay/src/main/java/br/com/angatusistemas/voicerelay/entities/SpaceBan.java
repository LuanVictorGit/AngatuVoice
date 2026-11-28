package br.com.angatusistemas.voicerelay.entities;

import br.com.angatusistemas.lib.database.Saveable;
import lombok.Getter;
import lombok.Setter;

/**
 * A person who may not come back to a space. The id is the space and the person joined by a bar.
 *
 * @author Angatu Sistemas
 */
@Getter
@Setter
public final class SpaceBan extends Saveable {

    private String id;
    private String space;
    private String person;
    private String reason;
    private String by;
    private long at;
}
