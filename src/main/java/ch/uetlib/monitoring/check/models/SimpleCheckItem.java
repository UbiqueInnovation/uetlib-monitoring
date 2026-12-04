package ch.uetlib.monitoring.check.models;

import org.apache.commons.lang3.Validate;

/** A {@link CheckItem} without any details besides its key. */
public record SimpleCheckItem(String key) implements CheckItem {

    public SimpleCheckItem {
        Validate.notBlank(key, "key must not be blank");
    }

    /**
     * Creates an item with a {@code type:id} key. Prefer this over the constructor; see {@link
     * CheckItem#key(String, String)} for when the convention matters.
     */
    public static SimpleCheckItem of(final String type, final String id) {
        return new SimpleCheckItem(CheckItem.key(type, id));
    }
}
