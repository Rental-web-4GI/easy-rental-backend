package com.yowyob.easyrental.modules.subscription.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.yowyob.easyrental.modules.subscription.dto.CreatePlanRequest;
import org.junit.jupiter.api.Test;

/**
 * Options de plan obsolètes ({@code has_geofencing}, {@code has_chat}) : contrôlées nulle part, elles ne sont
 * plus renvoyées par l'API ni modifiables (colonnes gardées, pas de migration).
 */
class SubscriptionPlanEntityJsonTest {

    private final ObjectMapper mapper = new ObjectMapper()
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Test
    void optionsObsoletes_absentesDeLaReponse() throws Exception {
        SubscriptionPlanEntity plan = SubscriptionPlanEntity.builder().name("PRO").maxAgencies(3).build();

        String json = mapper.writeValueAsString(plan);

        assertThat(json).contains("\"max_agencies\":3").doesNotContain("geofencing").doesNotContain("has_chat");
    }

    @Test
    void optionsObsoletes_ignoreesEnEntree() throws Exception {
        String json = "{\"name\":\"PRO\",\"has_geofencing\":true,\"has_chat\":true,\"price\":10,"
                + "\"duration_days\":30}";

        SubscriptionPlanEntity update = mapper.readValue(json, SubscriptionPlanEntity.class);
        CreatePlanRequest create = mapper.readValue(json, CreatePlanRequest.class);

        assertThat(update.getName()).isEqualTo("PRO");
        assertThat(update.getHasGeofencing()).isNotEqualTo(Boolean.TRUE);
        assertThat(update.getHasChat()).isNotEqualTo(Boolean.TRUE);
        assertThat(create.name()).isEqualTo("PRO");
    }
}
