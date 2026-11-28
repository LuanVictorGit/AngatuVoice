package br.com.angatusistemas.voicerelay.entities;

import br.com.angatusistemas.lib.database.Saveable;
import lombok.Getter;
import lombok.Setter;

/**
 * A profile or space picture (WebP or GIF, animated or not). It belongs to its uploader and is used once, by a profile
 * or a space; one nothing uses within an hour is deleted.
 *
 * @author Angatu Sistemas
 */
@Getter
@Setter
public final class Media extends Saveable {

    private String id;
    private String owner;
    private String kind;
    private String type;
    private long size;
    private int width;
    private int height;
    private boolean animated;
    private long createdAt;
    private boolean used;
}
