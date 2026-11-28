package br.com.angatusistemas.voicerelay.entities;

import br.com.angatusistemas.lib.database.Saveable;
import lombok.Getter;
import lombok.Setter;

/**
 * A silence still running for someone who is no longer in the space, given back if they join again. The id is the space
 * and the person joined by a bar.
 *
 * @author Angatu Sistemas
 */
@Getter
@Setter
public final class SpaceSilence extends Saveable {

    private String id;
    private String space;
    private long until;
}
