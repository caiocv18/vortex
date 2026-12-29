package br.com.vortex.authorization.config;

import io.quarkus.runtime.StartupEvent;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Sem AUTH_DEFAULT_ROLE o papel do cadastro é USER, e a regra é conferida na partida do serviço. */
@QuarkusTest
class RegistrationRoleWiringTest {

    @Inject
    RegistrationRole registrationRole;

    @Inject
    BeanManager beanManager;

    @Test
    void theDefaultIsUser() {
        assertEquals("USER", registrationRole.name());
    }

    @Test
    void observesTheStartup() {
        assertTrue(beanManager.resolveObserverMethods(new StartupEvent()).stream()
                .anyMatch(observer -> observer.getBeanClass() == RegistrationRole.class));
    }
}
