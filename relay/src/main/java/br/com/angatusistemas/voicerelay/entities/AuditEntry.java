package br.com.angatusistemas.voicerelay.entities;

import br.com.angatusistemas.lib.database.Saveable;
import lombok.Getter;
import lombok.Setter;

/**
 * One moderation action: who did it, to what, and in which space (empty for the server's own administrators).
 *
 * @author Angatu Sistemas
 */
@Getter
@Setter
public final class AuditEntry extends Saveable {

    private String id;
    private long at;
    private String by;
    private String byName;
    private String action;
    private String target;
    private String detail;
    private String space;
}
