package br.com.vortex.application.service;

import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** {@link MovimentoIdempotenteCenarios} no H2, o banco do {@code dev} e do modo leve. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@AutoConfigureRestTestClient
class MovimentoIdempotenteH2IntegrationTest extends MovimentoIdempotenteCenarios {
}
