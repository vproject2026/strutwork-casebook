package dev.strutwork.obfuscation;

import dev.strutwork.core.model.Sensitive;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ObfuscationTest {

    record Card(@Sensitive(Sensitive.Style.LAST4) String number, String brand) {
    }

    record Customer(@Sensitive(Sensitive.Style.EMAIL) String contact, @Sensitive String nickname, List<Card> cards, String api_key) {
    }

    private final DefaultMasker masker = new DefaultMasker(List.of("internalNote"), 2000);
    private final byte[] k1 = new byte[32];
    private final byte[] k2 = new byte[32];

    ObfuscationTest() {
        k2[0] = 1;
    }

    @Test
    void masksAnnotatedNamedAndNestedValues() {
        String text = masker.mask(new Customer("vinni@example.com", "Vin", List.of(new Card("4111111111111111", "visa")), "abc123"));
        assertThat(text).contains("v****@example.com", "****1111", "visa")
                .doesNotContain("vinni", "Vin\"", "41111", "abc123");
    }

    @Test
    void masksFreeTextAndConfiguredNames() {
        assertThat(masker.mask("paid with 4111 1111 1111 1111 by a.user@example.com, Bearer eyJ.abc"))
                .doesNotContain("4111", "a.user", "eyJ");
        assertThat(masker.mask(Map.of("internal_note", "hush", "card", 4111111111111111L))).doesNotContain("hush", "41111");
        assertThat(masker.mask("order 1234567890123")).contains("1234567890123");
    }

    @Test
    void redactsStructuredResponsesWithoutTouchingTheOriginal() {
        var tree = tools.jackson.databind.json.JsonMapper.shared().createObjectNode().put("password", "hunter2").put("n", 5);
        assertThat(masker.redact(tree).toString()).doesNotContain("hunter2").contains("5");
        assertThat(tree.get("password").stringValue()).isEqualTo("hunter2");
        assertThat(masker.redact(new Card("4111111111111111", "visa")).get("number").stringValue()).isEqualTo("****1111");
    }

    @Test
    void neverPrintsAValueItCannotRender() {
        Object broken = new Object() {
            public String getSecretThing() {
                throw new IllegalStateException("boom");
            }
        };
        assertThat(masker.mask(broken)).startsWith("[unprintable");
    }

    @Test
    void cipherRotatesKeysAndRejectsTampering() {
        String old = new FieldCipher(Map.of("a", k1), "a").encryptText("hello", "p");
        FieldCipher rotated = new FieldCipher(Map.of("a", k1, "b", k2), "b");
        assertThat(rotated.decryptText(old, "p")).isEqualTo("hello");
        assertThat(rotated.encryptText("hello", "p")).startsWith("b:");
        assertThatThrownBy(() -> rotated.decryptText(old, "other")).isInstanceOf(IllegalArgumentException.class);
        char flipped = old.charAt(10) == 'A' ? 'B' : 'A';
        assertThatThrownBy(() -> rotated.decryptText(old.substring(0, 10) + flipped + old.substring(11), "p"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void publicIdsRoundTripAndAreBoundToTheirType() {
        IdObfuscator ids = new IdObfuscator(k1);
        String first = ids.encode("order", 1);
        assertThat(first).hasSize(22).isNotEqualTo(ids.encode("order", 2));
        assertThat(ids.decode("order", first)).hasValue(1);
        assertThat(ids.decode("customer", first)).isEmpty();
        assertThat(ids.decode("order", "1")).isEmpty();
        assertThat(ids.decode("order", "not base64!")).isEmpty();
    }
}
