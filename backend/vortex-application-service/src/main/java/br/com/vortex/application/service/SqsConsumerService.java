package br.com.vortex.application.service;

import br.com.vortex.application.config.BusinessTime;
import br.com.vortex.application.dto.MovimentoEstoqueMessageDTO;
import br.com.vortex.application.exception.EstoqueInsuficienteException;
import br.com.vortex.application.exception.ResourceNotFoundException;
import br.com.vortex.application.model.MovimentoEstoque;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import br.com.vortex.application.repository.MovimentoEstoqueRepository;
import br.com.vortex.application.repository.ProdutoRepository;
import io.awspring.cloud.sqs.annotation.SqsListener;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * Serviço responsável por consumir mensagens das filas Amazon SQS.
 * Processa operações assíncronas relacionadas ao controle de estoque.
 * Registrado por {@code SqsConfig}, só com {@code sqs.enabled=true}.
 */
@Slf4j
public class SqsConsumerService {

    private final MovimentoEstoqueRepository movimentoEstoqueRepository;
    private final ProdutoRepository produtoRepository;
    private final SqsProducerService sqsProducerService;
    private final MovimentoEstoqueService movimentoEstoqueService;

    public SqsConsumerService(MovimentoEstoqueRepository movimentoEstoqueRepository,
                             ProdutoRepository produtoRepository,
                             SqsProducerService sqsProducerService,
                             MovimentoEstoqueService movimentoEstoqueService) {
        this.movimentoEstoqueRepository = movimentoEstoqueRepository;
        this.produtoRepository = produtoRepository;
        this.sqsProducerService = sqsProducerService;
        this.movimentoEstoqueService = movimentoEstoqueService;
    }

    /**
     * Processa mensagens de movimento de estoque da fila SQS.
     *
     * <p>Toda falha sobe, também a falta de estoque e o produto que não existe mais. O contêiner só apaga a mensagem
     * quando este método volta sem erro, então engolir a falha perderia um movimento que a API já aceitou com 201. A
     * mensagem volta para a fila, e a política de redrive a leva para a DLQ depois da terceira recepção sem sucesso.
     * Repetir vale até na falta de estoque: a fila não garante a ordem, e a entrada que cobre a saída pode chegar depois.
     *
     * <p>O SQS também pode entregar de novo uma mensagem que deu certo. Essa termina aqui sem gravar nem publicar nada, e
     * sai da fila. Por isso os eventos saem antes do commit: um que se perdesse depois dele não teria outra tentativa.
     *
     * @param message Mensagem com dados do movimento
     */
    @SqsListener("${sqs.queue.movimento-estoque}")
    @CacheEvict(value = "produtos", key = "#message.produtoId")
    @Transactional
    public void processarMovimentoEstoque(@Payload MovimentoEstoqueMessageDTO message) {
        log.info("Processando movimento de estoque assíncrono. OperationId: {}, Produto: {}, Tipo: {}", 
                message.getOperationId(), message.getProdutoId(), message.getTipoMovimentacao());

        try {
            // Um id vazio valeria para todas as mensagens sem id: só a primeira seria gravada
            if (!StringUtils.hasText(message.getOperationId())) {
                throw new IllegalArgumentException("Mensagem sem operationId");
            }

            // Até o microssegundo, que é o que a coluna guarda: o evento leva a mesma data que uma leitura depois
            LocalDateTime agora = LocalDateTime.now(BusinessTime.ZONE).truncatedTo(ChronoUnit.MICROS);
            if (movimentoEstoqueRepository.marcarOperacao(message.getOperationId(), agora) == 0) {
                // A mensagem inteira: ela sai da fila aqui, e este é o único registro do que trazia
                log.warn("Mensagem repetida, descartada: a operação já foi processada. {}", message);
                return;
            }

            // Busca o produto
            Produto produto = produtoRepository.buscarParaAtualizar(message.getProdutoId())
                    .orElseThrow(() -> new ResourceNotFoundException("Produto", "id", message.getProdutoId()));
            Integer estoqueAnterior = produto.getQuantidadeEmEstoque();

            // Cria o movimento de estoque
            MovimentoEstoque movimento = new MovimentoEstoque();
            movimento.setDataMovimento(agora);
            movimento.setTipoMovimentacao(message.getTipoMovimentacao());
            movimento.setQuantidadeMovimentada(message.getQuantidadeMovimentada());
            movimento.setProduto(produto);

            // Processa conforme o tipo de movimentação
            if (message.getTipoMovimentacao() == TipoMovimentacao.ENTRADA) {
                processarEntrada(produto, movimento, message);
            } else if (message.getTipoMovimentacao() == TipoMovimentacao.SAIDA) {
                processarSaida(produto, movimento, message);
            }

            // Salva o produto atualizado
            produtoRepository.save(produto);

            // Salva o movimento já no banco: o que ele só recusasse no commit cairia fora deste try, depois de os avisos
            // abaixo terem saído, e cada nova tentativa os repetiria
            movimentoEstoqueRepository.saveAndFlush(movimento);

            movimentoEstoqueService.publicarMovimentoCriado(movimento, estoqueAnterior, message.getUsuarioId());

            if (message.getTipoMovimentacao() == TipoMovimentacao.SAIDA) {
                avisarEstoqueBaixo(produto);
            }

            // Envia auditoria
            sqsProducerService.enviarAuditoria(
                    "MOVIMENTO_PROCESSADO",
                    "MovimentoEstoque",
                    movimento.getId(),
                    message.getUsuarioId(),
                    String.format("Movimento %s processado com sucesso. Produto: %d, Quantidade: %d", 
                            message.getTipoMovimentacao(), message.getProdutoId(), message.getQuantidadeMovimentada())
            );

            log.info("Movimento de estoque processado com sucesso. OperationId: {}, MovimentoId: {}", 
                    message.getOperationId(), movimento.getId());

        } catch (RuntimeException e) {
            // Quem registra a falha é o contêiner. O operationId é o que liga esse log à mensagem que ficou na DLQ
            throw new IllegalStateException("Movimento não processado. OperationId: " + message.getOperationId(), e);
        }
    }

    /**
     * Processa movimento de entrada de estoque.
     */
    private void processarEntrada(Produto produto, MovimentoEstoque movimento, MovimentoEstoqueMessageDTO message) {
        // Incrementa o estoque
        produto.somarAoSaldo(message.getQuantidadeMovimentada());
        movimento.setValorVenda(null);
        
        log.debug("Entrada processada. Produto: {}, Nova quantidade: {}", 
                produto.getId(), produto.getQuantidadeEmEstoque());
    }

    /**
     * Processa movimento de saída de estoque.
     */
    private void processarSaida(Produto produto, MovimentoEstoque movimento, MovimentoEstoqueMessageDTO message) {
        // Verifica se há estoque suficiente
        if (produto.getQuantidadeEmEstoque() < message.getQuantidadeMovimentada()) {
            throw new EstoqueInsuficienteException(
                    produto.getId(),
                    produto.getQuantidadeEmEstoque(),
                    message.getQuantidadeMovimentada()
            );
        }

        // Decrementa o estoque
        produto.setQuantidadeEmEstoque(produto.getQuantidadeEmEstoque() - message.getQuantidadeMovimentada());

        // Calcula o valor de venda
        BigDecimal valorVenda = produto.getValorFornecedor()
                .multiply(new BigDecimal("1.35"))
                .setScale(2, RoundingMode.HALF_UP);
        movimento.setValorVenda(valorVenda);

        log.debug("Saída processada. Produto: {}, Nova quantidade: {}, Valor venda: {}",
                produto.getId(), produto.getQuantidadeEmEstoque(), valorVenda);
    }

    /**
     * Notifica o estoque baixo (exemplo: menos de 10 unidades).
     */
    private void avisarEstoqueBaixo(Produto produto) {
        if (produto.getQuantidadeEmEstoque() < 10) {
            sqsProducerService.enviarNotificacaoEstoqueBaixo(
                    produto.getId(),
                    produto.getQuantidadeEmEstoque(),
                    10
            );
        }
    }

    /**
     * Processa notificações de estoque baixo.
     *
     * @param payload Conteúdo da mensagem
     * @param produtoId ID do produto
     * @param tipo Tipo de notificação
     */
    @SqsListener("${sqs.queue.notificacao-estoque}")
    public void processarNotificacaoEstoque(@Payload String payload,
                                          @Header(name = "produtoId", required = false) Long produtoId,
                                          @Header("tipo") String tipo) {
        log.info("Processando notificação de estoque. Tipo: {}, Produto: {}, Mensagem: {}", 
                tipo, produtoId, payload);

        try {
            // Aqui você pode implementar diferentes tipos de notificação:
            // - Envio de email
            // - Notificação push
            // - Integração com sistemas externos
            // - Criação de alertas no dashboard
            
            switch (tipo) {
                case "ESTOQUE_BAIXO":
                    log.warn("ALERTA: Estoque baixo detectado - {}", payload);
                    // Implementar lógica de notificação
                    break;
                case "PRODUTO_ESGOTADO":
                    log.error("CRÍTICO: Produto esgotado - {}", payload);
                    // Implementar lógica de notificação crítica
                    break;
                default:
                    log.info("Notificação genérica: {}", payload);
            }

        } catch (Exception e) {
            log.error("Erro ao processar notificação de estoque. Produto: {}, Erro: {}", 
                    produtoId, e.getMessage(), e);
        }
    }

    /**
     * Processa mensagens de auditoria.
     *
     * @param payload Detalhes da operação
     * @param operacao Tipo de operação
     * @param entidade Entidade afetada
     * @param entidadeId ID da entidade
     * @param usuarioId ID do usuário
     */
    @SqsListener("${sqs.queue.auditoria}")
    public void processarAuditoria(@Payload String payload,
                                 @Header("operacao") String operacao,
                                 @Header("entidade") String entidade,
                                 @Header(name = "entidadeId", required = false) Long entidadeId,
                                 @Header(name = "usuarioId", required = false) String usuarioId) {
        log.info("Processando auditoria. Operação: {}, Entidade: {}, ID: {}, Usuário: {}", 
                operacao, entidade, entidadeId, usuarioId);

        // O payload é String e o logback formata sem lançar, então não há falha a tratar aqui
        log.debug("Detalhes da auditoria: {}", payload);
    }
} 
