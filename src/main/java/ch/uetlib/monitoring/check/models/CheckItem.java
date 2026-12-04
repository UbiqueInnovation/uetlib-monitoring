package ch.uetlib.monitoring.check.models;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.apache.commons.lang3.Validate;

/**
 * A single, individually identifiable failure reported by an {@link
 * ch.uetlib.monitoring.check.ItemizedStatusCheck}.
 *
 * <p>Checks define their own (usually record) implementation carrying whatever typed details
 * describe the failure; the item itself is serialized into the check result. Use {@link
 * SimpleCheckItem} when the key is all there is to report.
 */
public interface CheckItem {

    /**
     * Identifies the failing thing, stable across evaluations, so that it can be suppressed. By
     * convention {@code type:id}, e.g. {@code job:ch.example.MyJob} or {@code region:ch}; build it
     * with {@link #key(String, String)}.
     */
    @JsonProperty
    String key();

    /**
     * Builds an item key following the {@code type:id} convention, e.g. {@code key("job",
     * MyJob.class.getCanonicalName())} gives {@code job:ch.example.MyJob}.
     *
     * <ul>
     *   <li><b>Should</b> be used in {@link #key()} implementations (or via {@link
     *       SimpleCheckItem#of(String, String)}) whenever the item is something other checks,
     *       libraries or projects report as well, such as a job, a dataset or a region: a
     *       suppression of an item in every check only matches if all of them build the same key.
     *   <li><b>Should</b> be used wherever a key is built to match an item, e.g. when creating a
     *       {@link ch.uetlib.monitoring.check.suppression.CheckSuppression} for an item from code.
     *   <li><b>Might</b> be skipped for items only ever reported by a single check, though using it
     *       there too keeps keys predictable for whoever suppresses them.
     * </ul>
     *
     * @param type the kind of item, e.g. {@code job}; must not be blank or contain {@code :}
     * @param id identifies the item among those of its type; must not be blank, may contain {@code
     *     :}
     */
    static String key(final String type, final String id) {
        Validate.notBlank(type, "type must not be blank");
        Validate.isTrue(!type.contains(":"), "type must not contain ':'");
        Validate.notBlank(id, "id must not be blank");
        return type + ":" + id;
    }
}
