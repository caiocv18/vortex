package br.com.vortex.application.service;

import br.com.vortex.application.dto.AlertaEstoqueEventDTO;
import br.com.vortex.application.dto.AuditoriaEventDTO;
import br.com.vortex.application.dto.MovimentoEstoqueEventDTO;
import br.com.vortex.application.dto.ProdutoDTO;
import br.com.vortex.application.dto.ProdutoEventDTO;
import br.com.vortex.application.model.MovimentoEstoque;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Monta os eventos de negócio uma vez para todos os brokers. Cada broker só diz se está ligado, se o
 * fallback está ligado e como enviar cada tipo de evento (tópico e chave no Kafka, routing key no RabbitMQ).
 * Uma falha ao montar ou enviar nunca derruba a operação de negócio: fica no log.
 */
public abstract class AbstractMessageBrokerService implements MessageBrokerService {

    private final Logger log = LoggerFactory.getLogger(getClass());

    protected abstract boolean isEnabled();

    protected abstract boolean isFallbackEnabled();

    protected abstract void enviarMovimento(MovimentoEstoqueEventDTO event);

    protected abstract void enviarProduto(ProdutoEventDTO event);

    protected abstract void enviarAlerta(AlertaEstoqueEventDTO event);

    protected abstract void enviarAuditoria(AuditoriaEventDTO event);

    @Override
    public void publicarMovimentoEstoque(MovimentoEstoque movimento, Produto produto,
                                         Integer estoqueAnterior, String userId) {
        if (!isEnabled()) {
            log.debug("{} desabilitado - evento de movimento não será publicado", getType());
            return;
        }
        publicarSemFalhar("movimento de estoque", () -> movimentoEvent(movimento, produto, estoqueAnterior, userId),
                this::enviarMovimento);
    }

    @Override
    public void publicarProdutoCriado(Produto produto, String userId) {
        publicarEventoProduto("CREATED", produto, null, userId);
    }

    @Override
    public void publicarProdutoAtualizado(Produto produto, ProdutoDTO dadosAnteriores, String userId) {
        publicarEventoProduto("UPDATED", produto, dadosAnteriores, userId);
    }

    @Override
    public void publicarProdutoExcluido(Produto produto, String userId) {
        publicarEventoProduto("DELETED", produto, null, userId);
    }

    @Override
    public void publicarAlertaEstoqueBaixo(Produto produto, Integer quantidadeMinima, String userId) {
        publicarAlertaEstoque("ESTOQUE_BAIXO", produto, quantidadeMinima, "MEDIUM",
                "Estoque baixo detectado para o produto: ", false, userId);
    }

    @Override
    public void publicarAlertaEstoqueEsgotado(Produto produto, String userId) {
        publicarAlertaEstoque("ESTOQUE_ESGOTADO", produto, 0, "HIGH", "Produto esgotado: ", true, userId);
    }

    @Override
    public void publicarAlertaEstoqueCritico(Produto produto, Integer quantidadeMinima, String userId) {
        publicarAlertaEstoque("ESTOQUE_CRITICO", produto, quantidadeMinima, "CRITICAL",
                "Estoque crítico para o produto: ", true, userId);
    }

    @Override
    public void publicarAuditoria(String acao, String entidade, Long entidadeId,
                                  String detalhes, String userId, String status, String erro) {
        if (!isEnabled()) return;
        publicarSemFalhar("auditoria", () -> {
            AuditoriaEventDTO event = new AuditoriaEventDTO();
            event.setAcao(acao);
            event.setEntidade(entidade);
            event.setEntidadeId(entidadeId);
            event.setDetalhes(detalhes);
            event.setResultado(status);
            event.setMensagemErro(erro);
            event.setUserId(userId);
            return event;
        }, this::enviarAuditoria);
    }

    /**
     * Trata a falha do envio em si: com fallback, só registra; sem fallback, propaga
     * (e o {@link #publicarSemFalhar} a registra sem derrubar a operação de negócio).
     */
    protected void tratarFalhaDeEnvio(String eventType, String destino, Exception e) {
        log.error("Erro crítico ao tentar publicar evento {} via {} - Destino: {}", eventType, getType(), destino, e);
        if (isFallbackEnabled()) {
            log.info("Fallback ativado - sistema continuará funcionando sem {}", getType());
        } else {
            throw new IllegalStateException("Falha crítica no " + getType() + " e fallback desabilitado", e);
        }
    }

    private void publicarEventoProduto(String action, Produto produto, ProdutoDTO dadosAnteriores, String userId) {
        if (!isEnabled()) return;
        publicarSemFalhar("produto", () -> {
            ProdutoEventDTO event = new ProdutoEventDTO();
            event.setAction(action);
            event.setProdutoId(produto.getId());
            event.setDescricao(produto.getDescricao());
            event.setValorFornecedor(produto.getValorFornecedor());
            event.setQuantidadeEmEstoque(produto.getQuantidadeEmEstoque());
            event.setTipoProdutoId(produto.getTipoProduto().getId());
            event.setTipoProdutoNome(produto.getTipoProduto().getNome());
            event.setDadosAnteriores(dadosAnteriores);
            event.setUserId(userId);
            return event;
        }, this::enviarProduto);
    }

    private void publicarAlertaEstoque(String tipoAlerta, Produto produto, Integer quantidadeMinima,
                                       String prioridade, String prefixoMensagem, Boolean acaoImediata, String userId) {
        if (!isEnabled()) return;
        publicarSemFalhar("alerta de estoque", () -> {
            AlertaEstoqueEventDTO event = new AlertaEstoqueEventDTO();
            event.setTipoAlerta(tipoAlerta);
            event.setProdutoId(produto.getId());
            event.setProdutoDescricao(produto.getDescricao());
            event.setQuantidadeAtual(produto.getQuantidadeEmEstoque());
            event.setQuantidadeMinima(quantidadeMinima);
            event.setTipoProduto(produto.getTipoProduto().getNome());
            event.setPrioridade(prioridade);
            event.setMensagem(prefixoMensagem + produto.getDescricao());
            event.setAcaoImediata(acaoImediata);
            event.setUserId(userId);
            return event;
        }, this::enviarAlerta);
    }

    private static MovimentoEstoqueEventDTO movimentoEvent(MovimentoEstoque movimento, Produto produto,
                                                           Integer estoqueAnterior, String userId) {
        MovimentoEstoqueEventDTO event = new MovimentoEstoqueEventDTO();
        event.setMovimentoId(movimento.getId());
        event.setProdutoId(produto.getId());
        event.setProdutoDescricao(produto.getDescricao());
        event.setTipoMovimentacao(movimento.getTipoMovimentacao());
        event.setQuantidadeMovimentada(movimento.getQuantidadeMovimentada());
        event.setValorVenda(movimento.getValorVenda());
        event.setValorFornecedor(produto.getValorFornecedor());
        event.setEstoqueAnterior(estoqueAnterior);
        event.setEstoqueAtual(produto.getQuantidadeEmEstoque());
        event.setDataMovimento(movimento.getDataMovimento());
        event.setTipoProduto(produto.getTipoProduto().getNome());
        event.setUserId(userId);

        // Os dois valores são de uma unidade, e o lucro é da saída inteira, como no relatório de lucro
        if (movimento.getTipoMovimentacao() == TipoMovimentacao.SAIDA && movimento.getValorVenda() != null) {
            event.setLucro(movimento.getValorVenda().subtract(produto.getValorFornecedor())
                    .multiply(BigDecimal.valueOf(movimento.getQuantidadeMovimentada())));
        }
        return event;
    }

    private <T> void publicarSemFalhar(String descricao, Supplier<T> montar, Consumer<T> enviar) {
        try {
            enviar.accept(montar.get());
        } catch (Exception e) {
            log.error("Erro ao publicar evento de {} via {}", descricao, getType(), e);
            if (isFallbackEnabled()) {
                log.info("Fallback ativado - operação continuará sem {}", getType());
            }
        }
    }
}
