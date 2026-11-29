package br.com.angatusistemas.voicerelay.entities;

import br.com.angatusistemas.lib.database.Saveable;
import lombok.Getter;
import lombok.Setter;

/**
 * A complaint about a person or a message, with a copy of what was reported as it was at that moment.
 *
 * @author Angatu Sistemas
 */
@Getter
@Setter
public final class Report extends Saveable {

    public static final String OPEN = "open";
    public static final String RESOLVED = "resolved";
    public static final String DISMISSED = "dismissed";

    private String id;
    private String reporter;
    private String reporterName;
    private String person;
    private String personName;
    private String message;
    private String chat;
    private String text;
    private long messageTs;
    private long messageSeq;
    private int attachments;
    private String reason;
    private long at;
    private String status;
    private String note;
    private String resolvedBy;
    private long resolvedAt;
}
