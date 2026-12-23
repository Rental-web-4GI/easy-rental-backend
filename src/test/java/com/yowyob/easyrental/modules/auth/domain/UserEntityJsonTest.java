package com.yowyob.easyrental.modules.auth.domain;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Le hash du mot de passe ne doit jamais sortir dans une réponse JSON. */
class UserEntityJsonTest {

    @Test
    void motDePasse_jamaisSerialise() throws Exception {
        ObjectMapper json = new ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        UserEntity user = UserEntity.builder().id(java.util.UUID.randomUUID()).email("a@b.cm").password("$2a$10$hash").role("CLIENT").build();

        String out = json.writeValueAsString(user);

        assertThat(out).doesNotContain("password").doesNotContain("$2a$10$hash").contains("a@b.cm");
    }
}
