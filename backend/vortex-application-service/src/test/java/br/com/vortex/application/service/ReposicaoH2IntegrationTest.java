package br.com.vortex.application.service;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** {@link ReposicaoCenarios} no H2, o banco do {@code dev} e do modo leve. */
@SpringBootTest
@ActiveProfiles("test")
class ReposicaoH2IntegrationTest extends ReposicaoCenarios {
}
