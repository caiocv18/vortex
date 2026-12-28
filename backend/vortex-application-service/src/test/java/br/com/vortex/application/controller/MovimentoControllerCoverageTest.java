package br.com.vortex.application.controller;

import br.com.vortex.application.dto.MovimentoEstoqueDTO;
import br.com.vortex.application.service.MovimentoEstoqueService;
import br.com.vortex.application.service.MovimentoIdempotenteService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * O usuário dos eventos do movimento é o nome do principal autenticado; chamado fora da cadeia HTTP, sem
 * autenticação, o movimento sai sem usuário.
 */
class MovimentoControllerCoverageTest {

    private final MovimentoEstoqueService service = mock(MovimentoEstoqueService.class);
    private final MovimentoIdempotenteService idempotente = mock(MovimentoIdempotenteService.class);
    private final MovimentoController controller = new MovimentoController(service, idempotente);

    @Test
    void criarComAutenticacaoPassaONomeDoPrincipal() {
        MovimentoEstoqueDTO pedido = new MovimentoEstoqueDTO();
        MovimentoEstoqueDTO criado = new MovimentoEstoqueDTO();
        when(service.criar(same(pedido), same("alice.estoque"))).thenReturn(criado);

        ResponseEntity<MovimentoEstoqueDTO> response = controller.criar(pedido, null,
                new UsernamePasswordAuthenticationToken("alice.estoque", null, List.of()));

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertSame(criado, response.getBody());
        verifyNoInteractions(idempotente);
    }

    @Test
    void criarComChavePassaOUuidEONomeDoPrincipal() {
        MovimentoEstoqueDTO pedido = new MovimentoEstoqueDTO();
        MovimentoEstoqueDTO criado = new MovimentoEstoqueDTO();
        UUID chave = UUID.randomUUID();
        when(idempotente.criar(same(pedido), same("alice.estoque"), eq(chave))).thenReturn(criado);

        ResponseEntity<MovimentoEstoqueDTO> response = controller.criar(pedido, chave.toString(),
                new UsernamePasswordAuthenticationToken("alice.estoque", null, List.of()));

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertSame(criado, response.getBody());
        verifyNoInteractions(service);
    }

    @Test
    void criarSemAutenticacaoSaiSemUsuario() {
        MovimentoEstoqueDTO pedido = new MovimentoEstoqueDTO();
        MovimentoEstoqueDTO criado = new MovimentoEstoqueDTO();
        when(service.criar(same(pedido), isNull())).thenReturn(criado);

        ResponseEntity<MovimentoEstoqueDTO> response = controller.criar(pedido, null, null);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertSame(criado, response.getBody());
        verify(service).criar(same(pedido), isNull());
    }
}
