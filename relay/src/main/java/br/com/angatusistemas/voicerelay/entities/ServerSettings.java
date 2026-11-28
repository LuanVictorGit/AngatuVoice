package br.com.angatusistemas.voicerelay.entities;

import br.com.angatusistemas.lib.database.Saveable;
import lombok.Getter;
import lombok.Setter;

/**
 * What an administrator changed about the server, in a single row. A value never set is null and keeps its default.
 *
 * @author Angatu Sistemas
 */
@Getter
@Setter
public final class ServerSettings extends Saveable {

    private String id;
    private String motd;
    private String spaceCreation;
    private Long maxUploadBytes;
    private Long attachmentLimitBytes;
    private Long mediaLimitBytes;
    private Integer sendsPerTenSeconds;
}
