package com.yowyob.easyrental.kernel.infrastructure.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.domain.port.out.KernelHttpPort;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelApplicationGrantAdapter.ApplicationGrant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class KernelApplicationGrantAdapterTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Mock
    private KernelHttpPort kernelHttpPort;

    private KernelApplicationGrantAdapter adapter;

    @BeforeEach
    void setUp() {
        KernelClientProperties properties = new KernelClientProperties();
        properties.setClientId("easy-rental-backend-test");
        adapter = new KernelApplicationGrantAdapter(kernelHttpPort, properties);
    }

    @Test
    void grant_putAvecLaSessionDuProprietaire_etLesPermissions() {
        UUID kernelOrgId = UUID.randomUUID();
        String path = "/api/organizations/" + kernelOrgId + "/application-grants/easy-rental-backend-test";
        List<String> permissions = List.of("resources:write", "organizations:read");
        KernelRequestContext ownerCtx = KernelRequestContext.builder()
                .bearerToken(Optional.of("owner-token")).tenantId(Optional.of("tenant-espace"))
                .userSession(true).build();
        when(kernelHttpPort.put(eq(path), any(), any())).thenReturn(Mono.just(JSON.createObjectNode()));

        StepVerifier.create(adapter.grant(kernelOrgId, permissions, ownerCtx)).expectNextCount(1).verifyComplete();

        ArgumentCaptor<KernelRequestContext> ctx = ArgumentCaptor.forClass(KernelRequestContext.class);
        verify(kernelHttpPort).put(eq(path), eq(Map.of("permissions", permissions)), ctx.capture());
        assertThat(ctx.getValue().bearerToken()).contains("owner-token");
        assertThat(ctx.getValue().tenantId()).contains("tenant-espace");
        assertThat(ctx.getValue().userSession()).isTrue();
        assertThat(ctx.getValue().organizationId()).contains(kernelOrgId);
    }

    @Test
    void revoke_deleteSurLaMemeAdresse_corpsVideAccepte() {
        UUID kernelOrgId = UUID.randomUUID();
        String path = "/api/organizations/" + kernelOrgId + "/application-grants/easy-rental-backend-test";
        when(kernelHttpPort.delete(eq(path), any())).thenReturn(Mono.empty());

        StepVerifier.create(adapter.revoke(kernelOrgId, KernelRequestContext.ofBearer("owner-token")))
                .verifyComplete();

        verify(kernelHttpPort).delete(eq(path), any());
    }

    @Test
    void mine_cleSeule_lectureDefensiveDesIdentifiants() throws Exception {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        UUID revoked = UUID.randomUUID();
        JsonNode data = JSON.readTree("""
                [{"organizationId":"%s","tenantId":"t-a","permissions":["resources:write","organizations:read"]},
                 {"organization_id":"%s","tenant_id":"t-b"},
                 {"id":"%s"},
                 {"organizationId":"%s","status":"REVOKED"},
                 {"organizationId":"pas-un-uuid"}]""".formatted(a, b, c, revoked));
        when(kernelHttpPort.get(eq(KernelApplicationGrantAdapter.MINE_PATH), any())).thenReturn(Mono.just(data));

        List<ApplicationGrant> grants = adapter.mine().collectList().block();

        assertThat(grants).extracting(ApplicationGrant::organizationId).containsExactly(a, b, c);
        assertThat(grants.get(0).tenantId()).isEqualTo("t-a");
        assertThat(grants.get(0).permissions()).containsExactly("resources:write", "organizations:read");
        assertThat(grants.get(1).tenantId()).isEqualTo("t-b");
        assertThat(grants.get(2).permissions()).isEmpty();
        ArgumentCaptor<KernelRequestContext> ctx = ArgumentCaptor.forClass(KernelRequestContext.class);
        verify(kernelHttpPort).get(eq(KernelApplicationGrantAdapter.MINE_PATH), ctx.capture());
        assertThat(ctx.getValue().anonymous()).isTrue();
        assertThat(ctx.getValue().bearerToken()).isEmpty();
    }

    @Test
    void mine_listeVide() throws Exception {
        when(kernelHttpPort.get(eq(KernelApplicationGrantAdapter.MINE_PATH), any()))
                .thenReturn(Mono.just(JSON.readTree("[]")));

        StepVerifier.create(adapter.mine()).verifyComplete();
    }

    @Test
    void parseGrants_enveloppeAvecItems_etOrganisationImbriquee() throws Exception {
        UUID a = UUID.randomUUID();
        JsonNode data = JSON.readTree("""
                {"items":[{"organization":{"id":"%s"},"permissions":[{"code":"third-parties:read"}]}]}"""
                .formatted(a));

        List<ApplicationGrant> grants = KernelApplicationGrantAdapter.parseGrants(data);

        assertThat(grants).hasSize(1);
        assertThat(grants.get(0).organizationId()).isEqualTo(a);
        assertThat(grants.get(0).permissions()).containsExactly("third-parties:read");
    }
}
