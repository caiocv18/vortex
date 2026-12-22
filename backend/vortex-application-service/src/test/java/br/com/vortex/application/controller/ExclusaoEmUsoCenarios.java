package br.com.vortex.application.controller;

import br.com.vortex.application.exception.ResourceInUseException;
import br.com.vortex.application.exception.ResourceNotFoundException;
import br.com.vortex.application.model.MovimentoEstoque;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.model.TipoProduto;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import br.com.vortex.application.repository.MovimentoEstoqueRepository;
import br.com.vortex.application.repository.ProdutoRepository;
import br.com.vortex.application.repository.TipoProdutoRepository;
import br.com.vortex.application.service.AuthServiceClient;
import br.com.vortex.application.service.ProdutoService;
import br.com.vortex.application.service.TipoProdutoService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Excluir o que outros registros ainda usam é conflito, não erro interno: produto com movimento e tipo com produto
 * respondem 409 com o motivo, e nada é apagado.
 *
 * <p>O serviço pergunta antes se há dependente, e a chave estrangeira do banco pega o que for gravado entre a
 * pergunta e o DELETE. Outra exclusão também pode chegar antes, e aí não sobra linha para apagar. Os testes de corrida
 * não dependem de relógio: o repositório que responde à pergunta é um mock, que sempre diz que não há dependente (e,
 * se for o caso, apaga o registro noutra transação), e o banco é o de verdade.
 *
 * <p>Os cenários são os mesmos no H2 e no PostgreSQL: num a chave vem do Hibernate, no outro da V1 do Flyway, que o
 * {@code validate} não confere. Um não prova o outro.
 */
abstract class ExclusaoEmUsoCenarios {

    private static final String PRODUTO_EM_USO =
            "Não é possível excluir um produto que possui movimentos de estoque associados";
    private static final String TIPO_EM_USO = "Não é possível excluir um tipo de produto que possui produtos associados";
    private static final ParameterizedTypeReference<Map<String, Object>> JSON_OBJECT = new ParameterizedTypeReference<>() {
    };

    @Autowired
    private RestTestClient client;

    @Autowired
    private TipoProdutoRepository tipoProdutoRepository;

    @Autowired
    private ProdutoRepository produtoRepository;

    @Autowired
    private MovimentoEstoqueRepository movimentoRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoBean
    private AuthServiceClient authServiceClient;

    private Long tipoId;
    private Long produtoId;
    private Long movimentoId;

    @BeforeEach
    void umTipoComUmProdutoComUmMovimento() {
        when(authServiceClient.validateToken(anyString())).thenReturn(CompletableFuture.completedFuture(
                Map.of("valid", true, "username", "exclusao", "userId", "1", "roles", List.of("USER"))));

        String marca = "Exclusao-" + UUID.randomUUID();
        TipoProduto tipo = new TipoProduto();
        tipo.setNome(marca);
        tipoId = tipoProdutoRepository.save(tipo).getId();

        Produto produto = new Produto();
        produto.setDescricao(marca);
        produto.setValorFornecedor(new BigDecimal("10.00"));
        produto.setTipoProduto(tipo);
        produtoId = produtoRepository.save(produto).getId();

        MovimentoEstoque movimento = new MovimentoEstoque();
        movimento.setProduto(produto);
        movimento.setTipoMovimentacao(TipoMovimentacao.ENTRADA);
        movimento.setQuantidadeMovimentada(1);
        movimentoId = movimentoRepository.save(movimento).getId();
    }

    @AfterEach
    void apagaOQueSobrou() {
        movimentoRepository.deleteAllById(List.of(movimentoId));
        produtoRepository.deleteAllById(List.of(produtoId));
        tipoProdutoRepository.deleteAllById(List.of(tipoId));
    }

    @Test
    void produtoComMovimentoRespondeConflitoEContinuaNoBanco() {
        assertConflito("/api/produtos/" + produtoId, PRODUTO_EM_USO);

        assertTrue(produtoRepository.existsById(produtoId));
    }

    @Test
    void tipoComProdutoRespondeConflitoEContinuaNoBanco() {
        assertConflito("/api/tipos-produto/" + tipoId, TIPO_EM_USO);

        assertTrue(tipoProdutoRepository.existsById(tipoId));
    }

    @Test
    void semDependentesAExclusaoFunciona() {
        movimentoRepository.deleteById(movimentoId);

        assertEquals(HttpStatus.NO_CONTENT, delete("/api/produtos/" + produtoId).getStatus());
        assertEquals(HttpStatus.NO_CONTENT, delete("/api/tipos-produto/" + tipoId).getStatus());

        assertFalse(produtoRepository.existsById(produtoId));
        assertFalse(tipoProdutoRepository.existsById(tipoId));
    }

    @Test
    void movimentoGravadoDepoisDaPerguntaTambemEhConflito() {
        ProdutoService service = new ProdutoService(produtoRepository, tipoProdutoRepository,
                mock(MovimentoEstoqueRepository.class));

        assertRecusaNaTransacao(PRODUTO_EM_USO, () -> service.excluir(produtoId));

        assertTrue(produtoRepository.existsById(produtoId));
    }

    @Test
    void produtoGravadoDepoisDaPerguntaTambemEhConflito() {
        TipoProdutoService service = new TipoProdutoService(tipoProdutoRepository, mock(ProdutoRepository.class));

        assertRecusaNaTransacao(TIPO_EM_USO, () -> service.excluir(tipoId));

        assertTrue(tipoProdutoRepository.existsById(tipoId));
    }

    @Test
    void produtoQueOutraExclusaoApagouAntesNaoEhEncontrado() {
        movimentoRepository.deleteById(movimentoId);
        MovimentoEstoqueRepository pergunta = mock(MovimentoEstoqueRepository.class);
        when(pergunta.existsByProduto(any())).thenAnswer(chamada -> apagaNoutraTransacao(produtoRepository, produtoId));
        ProdutoService service = new ProdutoService(produtoRepository, tipoProdutoRepository, pergunta);
        TransactionTemplate transacao = new TransactionTemplate(transactionManager);

        assertThrows(ResourceNotFoundException.class,
                () -> transacao.executeWithoutResult(status -> service.excluir(produtoId)));
    }

    @Test
    void tipoQueOutraExclusaoApagouAntesNaoEhEncontrado() {
        movimentoRepository.deleteById(movimentoId);
        produtoRepository.deleteById(produtoId);
        ProdutoRepository pergunta = mock(ProdutoRepository.class);
        when(pergunta.existsByTipoProduto(any())).thenAnswer(chamada -> apagaNoutraTransacao(tipoProdutoRepository, tipoId));
        TipoProdutoService service = new TipoProdutoService(tipoProdutoRepository, pergunta);
        TransactionTemplate transacao = new TransactionTemplate(transactionManager);

        assertThrows(ResourceNotFoundException.class,
                () -> transacao.executeWithoutResult(status -> service.excluir(tipoId)));
    }

    /** A exclusão que chega antes, confirmada por inteiro enquanto a do teste está no meio. Devolve "sem dependente". */
    private boolean apagaNoutraTransacao(JpaRepository<?, Long> repository, Long id) {
        TransactionTemplate outra = new TransactionTemplate(transactionManager);
        outra.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        outra.executeWithoutResult(status -> repository.deleteById(id));
        return false;
    }

    private void assertConflito(String path, String motivo) {
        EntityExchangeResult<Map<String, Object>> response = delete(path);

        assertEquals(HttpStatus.CONFLICT, response.getStatus(), () -> path + ": " + response.getResponseBody());
        assertEquals("RESOURCE_IN_USE", response.getResponseBody().get("errorCode"));
        assertEquals(motivo, response.getResponseBody().get("message"));
    }

    /** O serviço criado aqui não passa pelo proxy do Spring: a transação que o {@code @Transactional} abriria vem de fora. */
    private void assertRecusaNaTransacao(String motivo, Runnable exclusao) {
        TransactionTemplate transacao = new TransactionTemplate(transactionManager);

        ResourceInUseException erro = assertThrows(ResourceInUseException.class,
                () -> transacao.executeWithoutResult(status -> exclusao.run()));

        assertEquals(motivo, erro.getMessage());
    }

    private EntityExchangeResult<Map<String, Object>> delete(String path) {
        return client.delete().uri(path).headers(headers -> headers.setBearerAuth("token")).exchange()
                .returnResult(JSON_OBJECT);
    }
}
