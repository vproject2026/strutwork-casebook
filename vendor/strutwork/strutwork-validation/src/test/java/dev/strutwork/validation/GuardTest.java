package dev.strutwork.validation;

import dev.strutwork.core.error.BusinessException;
import dev.strutwork.core.service.ServiceDescriptor;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GuardTest {

    private final JsonMapper mapper = JsonMapper.shared();
    private final ServiceDescriptor<JsonNode, JsonNode> service =
            ServiceDescriptor.of("t.x", JsonNode.class, JsonNode.class).schema("schemas/test.json").build();

    @Test
    void schemaGuardReportsTheFieldButNotItsValue() {
        JsonSchemaGuard guard = new JsonSchemaGuard();
        assertThatCode(() -> guard.check(service, mapper.readTree("{\"quantity\":2}"))).doesNotThrowAnyException();
        assertThatThrownBy(() -> guard.check(service, mapper.readTree("{\"quantity\":-987}")))
                .isInstanceOf(BusinessException.class).hasMessageContaining("quantity").hasMessageNotContaining("987");
        assertThatThrownBy(() -> guard.check(service, mapper.readTree("{}"))).hasMessageContaining("required");
        assertThatThrownBy(() -> guard.load("schemas/absent.json")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void markupGuardRejectsActiveContentOnly() {
        MarkupGuard guard = new MarkupGuard();
        assertThatThrownBy(() -> guard.check(service, mapper.readTree("{\"a\":[{\"b\":\"<script>x</script>\"}]}")))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> guard.check(service, mapper.readTree("{\"a\":\"<b onclick=x>\"}")))
                .isInstanceOf(BusinessException.class);
        assertThatCode(() -> guard.check(service, mapper.readTree("{\"a\":\"5 < 6 and once = twice\"}"))).doesNotThrowAnyException();
    }
}
