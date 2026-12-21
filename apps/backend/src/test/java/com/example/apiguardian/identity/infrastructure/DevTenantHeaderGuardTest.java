package com.example.apiguardian.identity.infrastructure;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class DevTenantHeaderGuardTest {

    @Test
    void refusesTheTrustedHeaderOutsideLocalAndTest() {
        MockEnvironment prod = new MockEnvironment();
        prod.setActiveProfiles("prod");
        assertThatThrownBy(() -> new DevTenantHeaderGuard(true, prod)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("only with the 'local' or 'test' profile");
        assertThatThrownBy(() -> new DevTenantHeaderGuard(true, new MockEnvironment()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void allowsItForLocalAndTestAndWhenDisabled() {
        MockEnvironment local = new MockEnvironment();
        local.setActiveProfiles("local");
        assertThatCode(() -> new DevTenantHeaderGuard(true, local)).doesNotThrowAnyException();
        assertThatCode(() -> new DevTenantHeaderGuard(false, new MockEnvironment())).doesNotThrowAnyException();
    }
}
