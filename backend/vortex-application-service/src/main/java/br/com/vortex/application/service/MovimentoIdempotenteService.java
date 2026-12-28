package br.com.vortex.application.service;

import br.com.vortex.application.config.BusinessTime;
import br.com.vortex.application.dto.MovimentoEstoqueDTO;
import br.com.vortex.application.exception.ChaveIdempotenciaRecusadaException;
import br.com.vortex.application.exception.EstoqueInsuficienteException;
import br.com.vortex.application.exception.ResourceNotFoundException;
import br.com.vortex.application.model.MovimentoIdempotente;
import br.com.vortex.application.repository.MovimentoIdempotenteRepository;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * Movimento de estoque que pode ser pedido de novo, com a mesma chave, sem contar duas vezes (emenda do ADR 0016).
 */
@Service
public class MovimentoIdempotenteService {

    private final MovimentoIdempotenteRepository movimentoIdempotenteRepository;
    private final MovimentoEstoqueService movimentoEstoqueService;
    private final ProdutoService produtoService;
    private final TransactionTemplate transacao;

    public MovimentoIdempotenteService(MovimentoIdempotenteRepository movimentoIdempotenteRepository,
                                       MovimentoEstoqueService movimentoEstoqueService,
                                       ProdutoService produtoService,
                                       PlatformTransactionManager transactionManager) {
        this.movimentoIdempotenteRepository = movimentoIdempotenteRepository;
        this.movimentoEstoqueService = movimentoEstoqueService;
        this.produtoService = produtoService;
        this.transacao = new TransactionTemplate(transactionManager);
    }

    /**
     * Cria o movimento, uma vez só por usuário e chave.
     *
     * <p>Sem {@code @Transactional} de propósito, como em {@link ReposicaoService#repor}: a violação do UNIQUE condena a
     * transação, e a segunda tentativa precisa de uma nova, em que o movimento da outra chamada já aparece.
     *
     * @param pedido produto, tipo e quantidade; numa repetição têm de ser os mesmos
     * @param usuario quem pediu; a mesma chave de outra pessoa é outra chave
     * @param chave identifica o pedido; repetida, devolve o movimento que ele gravou, como está agora
     * @return o movimento gravado agora ou o que a chave já tinha
     * @throws ChaveIdempotenciaRecusadaException se a chave é de outro pedido ou de um movimento já excluído
     * @throws ResourceNotFoundException se o produto não for encontrado
     * @throws EstoqueInsuficienteException se não houver estoque suficiente para uma saída
     */
    @CacheEvict(value = "produtos", key = "#pedido.produtoId")
    public MovimentoEstoqueDTO criar(MovimentoEstoqueDTO pedido, String usuario, UUID chave) {
        try {
            return transacao.execute(status -> criarOuRepetir(pedido, usuario, chave));
        } catch (DataIntegrityViolationException _) {
            return transacao.execute(status -> criarOuRepetir(pedido, usuario, chave));
        }
    }

    private MovimentoEstoqueDTO criarOuRepetir(MovimentoEstoqueDTO pedido, String usuario, UUID chave) {
        Optional<MovimentoIdempotente> anterior =
                movimentoIdempotenteRepository.findByUsuarioAndChaveIdempotencia(usuario, chave);
        if (anterior.isPresent()) {
            return repetir(anterior.get(), pedido);
        }

        // A chave entra antes do movimento, e com flush: a chamada simultânea com a mesma chave espera esta no UNIQUE e
        // falha aqui. Sem o flush o INSERT ficaria para o commit, depois de o movimento publicar os eventos no broker
        MovimentoIdempotente registro = movimentoIdempotenteRepository.saveAndFlush(new MovimentoIdempotente(usuario, chave,
                pedido.getProdutoId(), pedido.getTipoMovimentacao(), pedido.getQuantidadeMovimentada(),
                LocalDateTime.now(BusinessTime.ZONE)));

        MovimentoEstoqueDTO criado =
                movimentoEstoqueService.criarComOperationId(pedido, usuario, operationId(pedido, usuario, chave));
        registro.responder(criado.getId(), criado.getDataMovimento());
        return criado;
    }

    private MovimentoEstoqueDTO repetir(MovimentoIdempotente anterior, MovimentoEstoqueDTO pedido) {
        if (!anterior.pediu(pedido.getProdutoId(), pedido.getTipoMovimentacao(), pedido.getQuantidadeMovimentada())) {
            throw new ChaveIdempotenciaRecusadaException(String.format(
                    "Este pedido já tinha sido feito com outros dados: %s de %d unidades do produto %d. Nada foi gravado "
                            + "agora; para outro movimento, comece um pedido novo, com outra Idempotency-Key.",
                    anterior.getTipoMovimentacao(), anterior.getQuantidade(), anterior.getProdutoId()));
        }
        if (anterior.getMovimentoId() == null) {
            // Foi para a fila, e a mensagem já saiu quando este registro foi gravado: responde o mesmo, sem mandar outra
            return new MovimentoEstoqueDTO(null, anterior.getCriadoEm(), anterior.getTipoMovimentacao(),
                    anterior.getQuantidade(), null, anterior.getProdutoId(),
                    produtoService.consultarSaldo(anterior.getProdutoId()).descricao());
        }
        try {
            return movimentoEstoqueService.buscarPorId(anterior.getMovimentoId());
        } catch (ResourceNotFoundException _) {
            throw new ChaveIdempotenciaRecusadaException(String.format(
                    "O movimento %d, que este pedido gravou, foi excluído depois. Nada foi gravado agora; para gravar de "
                            + "novo, comece um pedido novo, com outra Idempotency-Key.", anterior.getMovimentoId()));
        }
    }

    /**
     * O id da mensagem no modo assíncrono, pelo qual o consumidor descarta a repetida. Leva o usuário porque lá o id vale
     * para todos: com a chave pura, o movimento de outra pessoa com a mesma chave se perderia. Leva o conteúdo porque a
     * mensagem pode sair sem o registro da chave ficar, se o commit falhar: a chave volta com outra quantidade, é aceita, e
     * com o id da primeira mensagem uma das duas se perderia. Cabe nos 36 caracteres.
     */
    private static String operationId(MovimentoEstoqueDTO pedido, String usuario, UUID chave) {
        String operacao = usuario + '|' + chave + '|' + pedido.getProdutoId() + '|' + pedido.getTipoMovimentacao() + '|'
                + pedido.getQuantidadeMovimentada();
        return UUID.nameUUIDFromBytes(operacao.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
