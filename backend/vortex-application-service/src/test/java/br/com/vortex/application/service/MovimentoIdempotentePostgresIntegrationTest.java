package br.com.vortex.application.service;

import br.com.vortex.application.config.BusinessTime;
import br.com.vortex.application.config.PostgresContainerSupport;
import br.com.vortex.application.model.MovimentoIdempotente;
import br.com.vortex.application.repository.MovimentoIdempotenteRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.LocalDateTime;
import java.util.UUID;

import static br.com.vortex.application.model.enums.TipoMovimentacao.ENTRADA;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** {@link MovimentoIdempotenteCenarios} num PostgreSQL 18 real, com a tabela criada pela V5 do Flyway. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("postgres")
@AutoConfigureRestTestClient
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class MovimentoIdempotentePostgresIntegrationTest extends MovimentoIdempotenteCenarios {

    @Autowired
    private MovimentoIdempotenteRepository registros;

    @DynamicPropertySource
    static void banco(DynamicPropertyRegistry registry) {
        PostgresContainerSupport.registrar(registry);
    }

    /**
     * Duas chamadas simultâneas com a mesma chave violam o UNIQUE, e o Hibernate escreve no log o erro do banco. O detalhe
     * do PostgreSQL traria os valores da linha, com o nome de quem pediu.
     */
    @Test
    void aViolacaoDoUniqueNaoLevaONomeDoUsuarioParaOLog(CapturedOutput log) {
        String usuario = "usuario-" + UUID.randomUUID();
        UUID chave = UUID.randomUUID();
        MovimentoIdempotente gravado = registros.saveAndFlush(registro(usuario, chave));
        try {
            MovimentoIdempotente repetido = registro(usuario, chave);
            assertThatThrownBy(() -> registros.saveAndFlush(repetido)).isInstanceOf(DataIntegrityViolationException.class);
        } finally {
            registros.delete(gravado);
        }

        assertThat(log).contains("uk_movimento_idempotente_usuario_chave").doesNotContain(usuario);
    }

    private static MovimentoIdempotente registro(String usuario, UUID chave) {
        return new MovimentoIdempotente(usuario, chave, 1L, ENTRADA, 7, LocalDateTime.now(BusinessTime.ZONE));
    }
}
