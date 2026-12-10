package io.github.joeyzhou.hermes.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.common.SecretCrypto;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class RbacIsolationTest {

    private final AuthContextService authContextService = new AuthContextService();

    @Test
    void orgAdminCanAccessOwnDepartmentsButBlockedAcrossTenants() {
        UserContext admin = new UserContext("u-admin", "admin", "Org Admin", "acme", "hq", null, Role.ORG_ADMIN);

        assertThatCode(() -> authContextService.assertDepartmentAccess(admin, "acme", "finance"))
                .doesNotThrowAnyException();
        assertThatCode(() -> authContextService.assertProfileAccess(admin, "acme", "rnd", 2L))
                .doesNotThrowAnyException();

        assertThatThrownBy(() -> authContextService.assertTenantAccess(admin, "other-corp"))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThatThrownBy(() -> authContextService.assertProfileAccess(admin, "other-corp", "finance", 9L))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void builderAndMemberBlockedAcrossDepartmentsAndProfiles() {
        UserContext financeBuilder = new UserContext("u-fb", "fin_builder", "Fin Builder", "acme", "finance", 1L, Role.BUILDER);
        UserContext financeMember = new UserContext("u-fm", "fin_alice", "Alice", "acme", "finance", 1L, Role.MEMBER);

        assertThatCode(() -> authContextService.assertDepartmentAccess(financeBuilder, "acme", "finance"))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> authContextService.assertDepartmentAccess(financeBuilder, "acme", "rnd"))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);

        assertThatCode(() -> authContextService.assertProfileAccess(financeMember, "acme", "finance", 1L))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> authContextService.assertProfileAccess(financeMember, "acme", "finance", 2L))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThatThrownBy(() -> authContextService.assertRole(financeMember, Role.ORG_ADMIN, Role.BUILDER))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void secretCryptoEncryptsCredentialsAndVerifiesPasswordsSafely() {
        SecretCrypto crypto = new SecretCrypto("unit-test-32-byte-secret-key-0001");
        String cipher1 = crypto.encrypt("sk-upstream-real-key");
        String cipher2 = crypto.encrypt("sk-upstream-real-key");

        assertThat(cipher1).isNotEqualTo("sk-upstream-real-key");
        assertThat(cipher1).isNotEqualTo(cipher2);
        assertThat(crypto.decrypt(cipher1)).isEqualTo("sk-upstream-real-key");
        assertThat(crypto.decrypt(cipher2)).isEqualTo("sk-upstream-real-key");

        String hash = crypto.hashPassword("Demo@2026");
        assertThat(crypto.verifyPassword("Demo@2026", hash)).isTrue();
        assertThat(crypto.verifyPassword("wrong-pass", hash)).isFalse();
    }
}
