package br.com.angatusistemas.voice.entities;

import br.com.angatusistemas.lib.database.Saveable;
import lombok.Getter;
import lombok.Setter;

/**
 * An audio file the person brought to play as a notification; the bytes live in the data folder, under this id.
 *
 * @author Angatu Sistemas
 */
@Getter
@Setter
public final class CustomSound extends Saveable {

    private String id;
    private String name;
    private String kind;
    private String format;
    private String type;
    private long size;
    private Long durationMs;
    private long createdAt;
}
