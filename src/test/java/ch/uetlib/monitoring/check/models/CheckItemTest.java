package ch.uetlib.monitoring.check.models;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class CheckItemTest {

    @Test
    void key() {
        assertThat(CheckItem.key("job", "ch.example.MyJob")).isEqualTo("job:ch.example.MyJob");
        assertThat(CheckItem.key("dataset", "meteoswiss:icon:t2m"))
                .isEqualTo("dataset:meteoswiss:icon:t2m");
    }

    @Test
    void keyValidates() {
        assertThatThrownBy(() -> CheckItem.key("", "a"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CheckItem.key("job:x", "a"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CheckItem.key("job", " "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void simpleCheckItemOf() {
        assertThat(SimpleCheckItem.of("region", "ch")).isEqualTo(new SimpleCheckItem("region:ch"));
    }
}
