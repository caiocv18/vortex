package br.com.vortex.application.controller;

import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** {@link EscritaRecusadaCenarios} no H2, o banco do {@code dev} e do modo leve. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@AutoConfigureRestTestClient
class EscritaRecusadaH2IntegrationTest extends EscritaRecusadaCenarios {
}
