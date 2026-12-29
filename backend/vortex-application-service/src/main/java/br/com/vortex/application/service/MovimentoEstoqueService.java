package br.com.vortex.application.service;

import br.com.vortex.application.config.BusinessTime;
import br.com.vortex.application.dto.MovimentoEstoqueDTO;
import br.com.vortex.application.dto.MovimentoEstoqueMessageDTO;
import br.com.vortex.application.exception.EstoqueInsuficienteException;
import br.com.vortex.application.exception.ResourceNotFoundException;
import br.com.vortex.application.model.MovimentoEstoque;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import br.com.vortex.application.repository.MovimentoEstoqueRepository;
import br.com.vortex.application.repository.ProdutoRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.stream.Stream;

import static br.com.vortex.application.repository.MovimentoEstoqueSpecifications.comDescricaoDoProdutoContendo;
import static br.com.vortex.application.repository.MovimentoEstoqueSpecifications.doTipo;

/**
 * Serviço para operações relacionadas a MovimentoEstoque.
 *
 * <p>O produto guardado no cache leva o saldo, então toda gravação daqui o limpa. A edição pode mexer em dois produtos,
 * e a exclusão só recebe o id do movimento: as duas limpam todos. {@link #criarNaHora} e {@link #criarComOperationId} não
 * limpam, porque rodam dentro da transação de quem as chama: é essa classe que limpa, depois do commit.
 */
@Service
public class MovimentoEstoqueService {

    private static final String MOVIMENTO_ESTOQUE = "MovimentoEstoque";
    private static final String PRODUTO = "Produto";

    private final MovimentoEstoqueRepository movimentoEstoqueRepository;
    private final ProdutoRepository produtoRepository;
    // Nulo quando o SQS está desligado (sqs.enabled=false)
    private final SqsProducerService sqsProducerService;
    private final MessageBrokerService messageBrokerService;
    private final boolean processamentoAssincronoEnabled;

    public MovimentoEstoqueService(MovimentoEstoqueRepository movimentoEstoqueRepository,
                                  ProdutoRepository produtoRepository,
                                  ObjectProvider<SqsProducerService> sqsProducerService,
                                  MessageBrokerService messageBrokerService,
                                  @Value("${sqs.processamento.assincrono.enabled:false}") boolean processamentoAssincronoEnabled) {
        this.movimentoEstoqueRepository = movimentoEstoqueRepository;
        this.produtoRepository = produtoRepository;
        this.sqsProducerService = sqsProducerService.getIfAvailable();
        this.messageBrokerService = messageBrokerService;
        this.processamentoAssincronoEnabled = processamentoAssincronoEnabled;
        if (processamentoAssincronoEnabled && this.sqsProducerService == null) {
            throw new IllegalStateException(
                    "sqs.processamento.assincrono.enabled=true exige o SQS ligado (sqs.enabled=true, perfil sqs)");
        }
    }

    /**
     * Cria um novo movimento de estoque, de forma síncrona ou pela fila SQS conforme a configuração.
     *
     * @param movimentoEstoqueDTO DTO com os dados do movimento de estoque
     * @param usuarioId ID do usuário que está realizando a operação
     * @return DTO do movimento de estoque criado
     * @throws ResourceNotFoundException se o produto não for encontrado
     * @throws EstoqueInsuficienteException se não houver estoque suficiente para uma saída
     */
    @CacheEvict(value = "produtos", key = "#movimentoEstoqueDTO.produtoId")
    @Transactional
    public MovimentoEstoqueDTO criar(MovimentoEstoqueDTO movimentoEstoqueDTO, String usuarioId) {
        return criarNoModoLigado(movimentoEstoqueDTO, usuarioId, null);
    }

    /**
     * Como {@link #criar}, para quem já reconhece a repetição do pedido ({@link MovimentoIdempotenteService}).
     *
     * @param movimentoEstoqueDTO DTO com os dados do movimento de estoque
     * @param usuarioId ID do usuário que está realizando a operação
     * @param operationId id da mensagem no modo assíncrono, o mesmo a cada repetição; no síncrono não é usado
     * @return DTO do movimento de estoque criado
     * @throws ResourceNotFoundException se o produto não for encontrado
     * @throws EstoqueInsuficienteException se não houver estoque suficiente para uma saída
     */
    @Transactional
    public MovimentoEstoqueDTO criarComOperationId(MovimentoEstoqueDTO movimentoEstoqueDTO, String usuarioId, String operationId) {
        return criarNoModoLigado(movimentoEstoqueDTO, usuarioId, operationId);
    }

    /** Com o {@code operationId} nulo, quem gera o da mensagem é o {@link SqsProducerService}. */
    private MovimentoEstoqueDTO criarNoModoLigado(MovimentoEstoqueDTO movimentoEstoqueDTO, String usuarioId, String operationId) {
        // Se processamento assíncrono estiver habilitado, envia para SQS
        if (processamentoAssincronoEnabled) {
            return criarAssincrono(movimentoEstoqueDTO, usuarioId, operationId);
        }
        
        // Processamento síncrono (comportamento original)
        return criarSincrono(movimentoEstoqueDTO, usuarioId);
    }

    /**
     * Cria o movimento na hora, mesmo com o processamento assíncrono ligado: para quem precisa do id do movimento.
     *
     * @param movimentoEstoqueDTO DTO com os dados do movimento de estoque
     * @param usuarioId ID do usuário que está realizando a operação
     * @return DTO do movimento de estoque criado
     * @throws ResourceNotFoundException se o produto não for encontrado
     */
    @Transactional
    public MovimentoEstoqueDTO criarNaHora(MovimentoEstoqueDTO movimentoEstoqueDTO, String usuarioId) {
        return criarSincrono(movimentoEstoqueDTO, usuarioId);
    }

    /**
     * Cria movimento de estoque de forma assíncrona via SQS.
     */
    private MovimentoEstoqueDTO criarAssincrono(MovimentoEstoqueDTO movimentoEstoqueDTO, String usuarioId, String operationId) {
        // Valida se o produto existe antes de enviar para a fila
        Produto produto = produtoRepository.findById(movimentoEstoqueDTO.getProdutoId())
                .orElseThrow(() -> new ResourceNotFoundException(PRODUTO, "id", movimentoEstoqueDTO.getProdutoId()));

        // Cria mensagem para SQS
        MovimentoEstoqueMessageDTO message = new MovimentoEstoqueMessageDTO();
        message.setOperationId(operationId);
        message.setTipoMovimentacao(movimentoEstoqueDTO.getTipoMovimentacao());
        message.setQuantidadeMovimentada(movimentoEstoqueDTO.getQuantidadeMovimentada());
        message.setProdutoId(movimentoEstoqueDTO.getProdutoId());
        message.setValorFornecedor(produto.getValorFornecedor());
        message.setUsuarioId(usuarioId);
        message.setPrioridade("NORMAL");

        // Envia para SQS
        sqsProducerService.enviarMovimentoEstoque(message);

        // Retorna DTO com informações básicas (sem ID do movimento, pois será processado assincronamente)
        MovimentoEstoqueDTO responseDTO = new MovimentoEstoqueDTO();
        responseDTO.setTipoMovimentacao(movimentoEstoqueDTO.getTipoMovimentacao());
        responseDTO.setQuantidadeMovimentada(movimentoEstoqueDTO.getQuantidadeMovimentada());
        responseDTO.setProdutoId(movimentoEstoqueDTO.getProdutoId());
        responseDTO.setProdutoDescricao(produto.getDescricao());
        responseDTO.setDataMovimento(agora());

        // Envia auditoria
        sqsProducerService.enviarAuditoria(
                "MOVIMENTO_ENVIADO_SQS",
                MOVIMENTO_ESTOQUE,
                null,
                usuarioId,
                String.format("Movimento %s enviado para processamento assíncrono. Produto: %d, Quantidade: %d, OperationId: %s", 
                        movimentoEstoqueDTO.getTipoMovimentacao(), 
                        movimentoEstoqueDTO.getProdutoId(), 
                        movimentoEstoqueDTO.getQuantidadeMovimentada(),
                        message.getOperationId())
        );

        return responseDTO;
    }

    /**
     * Cria movimento de estoque de forma síncrona (comportamento original).
     */
    private MovimentoEstoqueDTO criarSincrono(MovimentoEstoqueDTO movimentoEstoqueDTO, String usuarioId) {
        Produto produto = produtoRepository.buscarParaAtualizar(movimentoEstoqueDTO.getProdutoId())
                .orElseThrow(() -> new ResourceNotFoundException(PRODUTO, "id", movimentoEstoqueDTO.getProdutoId()));
        
        // Armazenar estoque anterior para o evento Kafka
        Integer estoqueAnterior = produto.getQuantidadeEmEstoque();
        
        MovimentoEstoque movimentoEstoque = new MovimentoEstoque();
        movimentoEstoque.setDataMovimento(agora());
        movimentoEstoque.setTipoMovimentacao(movimentoEstoqueDTO.getTipoMovimentacao());
        movimentoEstoque.setQuantidadeMovimentada(movimentoEstoqueDTO.getQuantidadeMovimentada());
        movimentoEstoque.setProduto(produto);
        
        // Lógica específica para cada tipo de movimentação
        if (movimentoEstoqueDTO.getTipoMovimentacao() == TipoMovimentacao.ENTRADA) {
            // Para ENTRADA, incrementa o estoque e não define valor de venda
            produto.somarAoSaldo(movimentoEstoqueDTO.getQuantidadeMovimentada());
            movimentoEstoque.setValorVenda(null);
        } else if (movimentoEstoqueDTO.getTipoMovimentacao() == TipoMovimentacao.SAIDA) {
            // Para SAIDA, verifica se há estoque suficiente
            if (produto.getQuantidadeEmEstoque() < movimentoEstoqueDTO.getQuantidadeMovimentada()) {
                throw new EstoqueInsuficienteException(
                        produto.getId(), 
                        produto.getQuantidadeEmEstoque(), 
                        movimentoEstoqueDTO.getQuantidadeMovimentada());
            }
            
            // Decrementa o estoque
            produto.setQuantidadeEmEstoque(produto.getQuantidadeEmEstoque() - movimentoEstoqueDTO.getQuantidadeMovimentada());
            
            // Calcula o valor de venda como valorFornecedor * 1.35
            BigDecimal valorVenda = produto.getValorFornecedor()
                    .multiply(new BigDecimal("1.35"))
                    .setScale(2, RoundingMode.HALF_UP);
            
            movimentoEstoque.setValorVenda(valorVenda);
        }
        
        // Salva o produto atualizado
        produtoRepository.save(produto);
        
        // Salva o movimento de estoque
        MovimentoEstoque savedMovimento = movimentoEstoqueRepository.save(movimentoEstoque);
        
        publicarMovimentoCriado(savedMovimento, estoqueAnterior, usuarioId);

        return mapToDTO(savedMovimento);
    }

    /** Só até o microssegundo, que é o que a coluna guarda: a resposta da criação traz a mesma data que uma leitura depois. */
    private static LocalDateTime agora() {
        return LocalDateTime.now(BusinessTime.ZONE).truncatedTo(ChronoUnit.MICROS);
    }

    /**
     * Publica no broker o movimento recém-gravado, o alerta de estoque e a auditoria. É o mesmo para os dois caminhos: o
     * síncrono e o {@link SqsConsumerService}.
     *
     * <p>Chamar na transação do movimento, depois de gravá-lo: o evento leva o id. Os eventos saem antes do commit, então,
     * se ele falhar, sobra um evento de um movimento que não existe (emenda do ADR 0018).
     *
     * @param movimento Movimento gravado, com o produto já no saldo novo
     * @param estoqueAnterior Saldo do produto antes do movimento
     * @param usuarioId ID do usuário que pediu o movimento
     */
    public void publicarMovimentoCriado(MovimentoEstoque movimento, Integer estoqueAnterior, String usuarioId) {
        if (!messageBrokerService.isAvailable()) {
            return;
        }
        Produto produto = movimento.getProduto();
        messageBrokerService.publicarMovimentoEstoque(movimento, produto, estoqueAnterior, usuarioId);
        verificarAlertas(produto, usuarioId);
        messageBrokerService.publicarAuditoria(
                "MOVIMENTO_CRIADO",
                MOVIMENTO_ESTOQUE,
                movimento.getId(),
                String.format("Movimento %s criado. Produto: %d, Quantidade: %d",
                        movimento.getTipoMovimentacao(),
                        produto.getId(),
                        movimento.getQuantidadeMovimentada()),
                usuarioId,
                "SUCCESS",
                null
        );
    }

    /**
     * Verifica se é necessário gerar alertas de estoque após movimentação.
     */
    private void verificarAlertas(Produto produto, String usuarioId) {
        Integer quantidadeAtual = produto.getQuantidadeEmEstoque();
        
        if (quantidadeAtual <= 0) {
            messageBrokerService.publicarAlertaEstoqueEsgotado(produto, usuarioId);
        } else if (quantidadeAtual <= 5) {
            messageBrokerService.publicarAlertaEstoqueCritico(produto, 5, usuarioId);
        } else if (quantidadeAtual <= 10) {
            messageBrokerService.publicarAlertaEstoqueBaixo(produto, 10, usuarioId);
        }
    }

    /**
     * Busca uma página de movimentos de estoque, com filtros opcionais pela descrição do produto e pelo tipo.
     *
     * @param q trecho da descrição do produto (contém, sem diferenciar maiúsculas); nulo ou em branco não filtra
     * @param tipo tipo de movimentação; nulo traz entradas e saídas
     * @param pageable página, tamanho e ordenação
     * @return Página de DTOs dos movimentos de estoque
     */
    @Transactional(readOnly = true)
    public Page<MovimentoEstoqueDTO> buscar(String q, TipoMovimentacao tipo, Pageable pageable) {
        Specification<MovimentoEstoque> filtro = Specification.unrestricted();
        if (tipo != null) {
            filtro = filtro.and(doTipo(tipo));
        }
        String trecho = TextoDeBusca.trecho(q);
        if (!trecho.isEmpty()) {
            filtro = filtro.and(comDescricaoDoProdutoContendo(trecho));
        }

        return movimentoEstoqueRepository.findAll(filtro, Paginacao.comDesempatePorId(pageable)).map(this::mapToDTO);
    }

    /**
     * Busca um movimento de estoque pelo ID.
     *
     * @param id ID do movimento de estoque
     * @return DTO do movimento de estoque
     * @throws ResourceNotFoundException se o movimento de estoque não for encontrado
     */
    @Transactional(readOnly = true)
    public MovimentoEstoqueDTO buscarPorId(Long id) {
        MovimentoEstoque movimentoEstoque = movimentoEstoqueRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(MOVIMENTO_ESTOQUE, "id", id));
        
        return mapToDTO(movimentoEstoque);
    }

    /**
     * Atualiza um movimento de estoque.
     * Atenção: Esta operação é complexa e deve garantir a consistência do estoque.
     *
     * <p>Corrigir uma saída não muda o preço da venda, mesmo que o custo do produto tenha mudado desde então. O preço
     * sai do custo atual quando a edição faz outra venda (troca de produto, entrada que vira saída) ou não há preço gravado.
     *
     * @param id ID do movimento de estoque
     * @param movimentoEstoqueDTO DTO com os novos dados do movimento de estoque
     * @return DTO do movimento de estoque atualizado
     * @throws ResourceNotFoundException se o movimento de estoque ou o produto não for encontrado
     * @throws EstoqueInsuficienteException se não houver estoque suficiente para uma saída
     */
    @CacheEvict(value = "produtos", allEntries = true)
    @Transactional
    public MovimentoEstoqueDTO atualizar(Long id, MovimentoEstoqueDTO movimentoEstoqueDTO) {
        travarProdutos(id, movimentoEstoqueDTO.getProdutoId());
        MovimentoEstoque movimentoEstoque = movimentoEstoqueRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(MOVIMENTO_ESTOQUE, "id", id));
        
        Produto produto = produtoRepository.findById(movimentoEstoqueDTO.getProdutoId())
                .orElseThrow(() -> new ResourceNotFoundException(PRODUTO, "id", movimentoEstoqueDTO.getProdutoId()));
        
        // O estorno do movimento antigo é no produto que o recebeu, que a troca pode ter deixado de ser o do DTO
        Produto produtoOriginal = movimentoEstoque.getProduto();
        boolean mesmoProduto = produtoOriginal.getId().equals(produto.getId());
        long estorno = -efeitoNoSaldo(movimentoEstoque.getTipoMovimentacao(), movimentoEstoque.getQuantidadeMovimentada());
        long efeitoNovo = efeitoNoSaldo(movimentoEstoqueDTO.getTipoMovimentacao(), movimentoEstoqueDTO.getQuantidadeMovimentada());

        // No mesmo produto, uma entrada nova pode repor o que o estorno da antiga tira; uma saída só tira mais
        recusarEntradaJaUsada(produtoOriginal, mesmoProduto ? estorno + Math.max(efeitoNovo, 0) : estorno, movimentoEstoque);
        long disponivel = mesmoProduto ? produto.getQuantidadeEmEstoque() + estorno : produto.getQuantidadeEmEstoque();
        if (disponivel + efeitoNovo < 0) {
            throw new EstoqueInsuficienteException(produto.getId(), disponivel, movimentoEstoqueDTO.getQuantidadeMovimentada());
        }

        if (mesmoProduto) {
            // Numa conta só: separado, o estorno de uma saída passaria do máximo antes de a saída nova descontar
            produto.somarAoSaldo(estorno + efeitoNovo);
        } else {
            // O antigo dispensa o save: veio carregado com o movimento, e o Hibernate grava a mudança no commit
            produtoOriginal.somarAoSaldo(estorno);
            produto.somarAoSaldo(efeitoNovo);
        }

        boolean vendaJaTemPreco = mesmoProduto && movimentoEstoque.getTipoMovimentacao() == TipoMovimentacao.SAIDA
                && movimentoEstoque.getValorVenda() != null;
        if (movimentoEstoqueDTO.getTipoMovimentacao() == TipoMovimentacao.ENTRADA) {
            movimentoEstoque.setValorVenda(null);
        } else if (movimentoEstoqueDTO.getTipoMovimentacao() == TipoMovimentacao.SAIDA && !vendaJaTemPreco) {
            // Calcula o valor de venda como valorFornecedor * 1.35
            BigDecimal valorVenda = produto.getValorFornecedor()
                    .multiply(new BigDecimal("1.35"))
                    .setScale(2, RoundingMode.HALF_UP);
            
            movimentoEstoque.setValorVenda(valorVenda);
        }
        
        // Atualiza os dados do movimento
        movimentoEstoque.setTipoMovimentacao(movimentoEstoqueDTO.getTipoMovimentacao());
        movimentoEstoque.setQuantidadeMovimentada(movimentoEstoqueDTO.getQuantidadeMovimentada());
        movimentoEstoque.setProduto(produto);
        
        // Salva o produto atualizado
        produtoRepository.save(produto);
        
        // Salva o movimento de estoque
        MovimentoEstoque updatedMovimento = movimentoEstoqueRepository.save(movimentoEstoque);
        
        return mapToDTO(updatedMovimento);
    }

    /**
     * Exclui um movimento de estoque.
     * Atenção: Esta operação é complexa e deve garantir a consistência do estoque.
     *
     * @param id ID do movimento de estoque
     * @throws ResourceNotFoundException se o movimento de estoque não for encontrado
     */
    @CacheEvict(value = "produtos", allEntries = true)
    @Transactional
    public void excluir(Long id) {
        travarProdutos(id, null);
        MovimentoEstoque movimentoEstoque = movimentoEstoqueRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(MOVIMENTO_ESTOQUE, "id", id));
        
        // Reverte o efeito do movimento no estoque
        Produto produto = movimentoEstoque.getProduto();
        long estorno = -efeitoNoSaldo(movimentoEstoque.getTipoMovimentacao(), movimentoEstoque.getQuantidadeMovimentada());
        recusarEntradaJaUsada(produto, estorno, movimentoEstoque);
        produto.somarAoSaldo(estorno);

        // Salva o produto atualizado
        produtoRepository.save(produto);
        
        // Exclui o movimento de estoque
        movimentoEstoqueRepository.delete(movimentoEstoque);
    }

    /** Quanto o movimento soma ao saldo: a entrada soma, a saída tira, e um sem tipo não mexe. */
    private static long efeitoNoSaldo(TipoMovimentacao tipo, Integer quantidade) {
        if (tipo == null) {
            return 0;
        }
        return tipo == TipoMovimentacao.ENTRADA ? quantidade : -quantidade;
    }

    /** Uma entrada que já foi vendida não se desfaz. */
    private static void recusarEntradaJaUsada(Produto produto, long mudanca, MovimentoEstoque entrada) {
        if (produto.getQuantidadeEmEstoque() + mudanca < 0) {
            throw new EstoqueInsuficienteException(String.format(
                    "Esta entrada já foi usada. Quantidade da entrada: %d, em estoque: %d",
                    entrada.getQuantidadeMovimentada(), produto.getQuantidadeEmEstoque()));
        }
    }

    /**
     * Trava o movimento e depois o produto dele e o novo, se houver, antes de qualquer um ser carregado. Os produtos em
     * ordem de id, para duas trocas cruzadas não se esperarem. O que não existe fica para as buscas de quem chama, que dão o erro.
     */
    private void travarProdutos(Long movimentoId, Long novoProdutoId) {
        Stream.concat(movimentoEstoqueRepository.travarEBuscarProdutoId(movimentoId).stream(), Stream.ofNullable(novoProdutoId))
                .distinct()
                .sorted()
                .forEach(produtoRepository::buscarParaAtualizar);
    }

    /**
     * Converte uma entidade MovimentoEstoque para um DTO.
     *
     * @param movimentoEstoque Entidade MovimentoEstoque
     * @return DTO do movimento de estoque
     */
    private MovimentoEstoqueDTO mapToDTO(MovimentoEstoque movimentoEstoque) {
        MovimentoEstoqueDTO movimentoEstoqueDTO = new MovimentoEstoqueDTO();
        movimentoEstoqueDTO.setId(movimentoEstoque.getId());
        movimentoEstoqueDTO.setDataMovimento(movimentoEstoque.getDataMovimento());
        movimentoEstoqueDTO.setTipoMovimentacao(movimentoEstoque.getTipoMovimentacao());
        movimentoEstoqueDTO.setQuantidadeMovimentada(movimentoEstoque.getQuantidadeMovimentada());
        movimentoEstoqueDTO.setValorVenda(movimentoEstoque.getValorVenda());
        movimentoEstoqueDTO.setProdutoId(movimentoEstoque.getProduto().getId());
        movimentoEstoqueDTO.setProdutoDescricao(movimentoEstoque.getProduto().getDescricao());

        return movimentoEstoqueDTO;
    }
}
