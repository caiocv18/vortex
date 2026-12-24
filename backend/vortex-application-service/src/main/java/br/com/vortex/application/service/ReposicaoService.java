package br.com.vortex.application.service;

import br.com.vortex.application.config.BusinessTime;
import br.com.vortex.application.dto.MovimentoEstoqueDTO;
import br.com.vortex.application.dto.ReposicaoDTO;
import br.com.vortex.application.dto.SaldoProdutoDTO;
import br.com.vortex.application.exception.ReposicaoRecusadaException;
import br.com.vortex.application.exception.ResourceNotFoundException;
import br.com.vortex.application.model.Reposicao;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import br.com.vortex.application.repository.MovimentoEstoqueRepository;
import br.com.vortex.application.repository.ReposicaoRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * Reposição de estoque que pode ser repetida sem somar duas vezes (ADR 0016).
 */
@Service
public class ReposicaoService {

    private final ReposicaoRepository reposicaoRepository;
    private final MovimentoEstoqueRepository movimentoEstoqueRepository;
    private final MovimentoEstoqueService movimentoEstoqueService;
    private final ProdutoService produtoService;
    private final TransactionTemplate transacao;
    private final int maxQuantidade;

    public ReposicaoService(ReposicaoRepository reposicaoRepository,
                            MovimentoEstoqueRepository movimentoEstoqueRepository,
                            MovimentoEstoqueService movimentoEstoqueService,
                            ProdutoService produtoService,
                            PlatformTransactionManager transactionManager,
                            @Value("${vortex.mcp.reposicao.max-quantidade}") int maxQuantidade) {
        this.reposicaoRepository = reposicaoRepository;
        this.movimentoEstoqueRepository = movimentoEstoqueRepository;
        this.movimentoEstoqueService = movimentoEstoqueService;
        this.produtoService = produtoService;
        this.transacao = new TransactionTemplate(transactionManager);
        this.maxQuantidade = maxQuantidade;
    }

    /**
     * Registra uma ENTRADA de estoque, uma vez só por chave.
     *
     * <p>Sem {@code @Transactional} de propósito: entre duas chamadas simultâneas com a mesma chave quem decide é o
     * UNIQUE. A violação condena a transação, então a segunda tentativa precisa de uma nova, em que a reposição da
     * outra já aparece.
     *
     * @param produtoId id do produto
     * @param quantidade unidades, de 1 ao teto
     * @param justificativa por que repor; numa repetição vale a da primeira chamada
     * @param chaveIdempotencia identifica a reposição; repetida, devolve a que já existe
     * @param usuario quem pediu
     * @return a reposição gravada agora ou a que a chave já tinha
     * @throws ReposicaoRecusadaException se a chamada tem de ser corrigida antes de repetir
     * @throws ResourceNotFoundException se o produto não for encontrado
     */
    @CacheEvict(value = "produtos", key = "#produtoId")
    public ReposicaoDTO repor(Long produtoId, Integer quantidade, String justificativa, String chaveIdempotencia,
                              String usuario) {
        if (quantidade < 1 || quantidade > maxQuantidade) {
            throw new ReposicaoRecusadaException(
                    "A quantidade deve ficar entre 1 e " + maxQuantidade + " unidades por chamada; veio " + quantidade + ".");
        }
        String chave = texto("chaveIdempotencia", chaveIdempotencia, Reposicao.TAMANHO_DA_CHAVE);
        String motivo = texto("justificativa", justificativa, Reposicao.TAMANHO_DA_JUSTIFICATIVA);

        try {
            return transacao.execute(status -> reporOuRepetir(produtoId, quantidade, motivo, chave, usuario));
        } catch (DataIntegrityViolationException _) {
            return transacao.execute(status -> reporOuRepetir(produtoId, quantidade, motivo, chave, usuario));
        }
    }

    private ReposicaoDTO reporOuRepetir(Long produtoId, Integer quantidade, String justificativa, String chave,
                                        String usuario) {
        Optional<Reposicao> anterior = reposicaoRepository.findByChaveIdempotencia(chave);
        if (anterior.isPresent()) {
            return repetir(anterior.get(), produtoId, quantidade);
        }

        // A chave entra antes do movimento, e com flush: a chamada simultânea com a mesma chave espera esta no UNIQUE e
        // falha aqui. Sem o flush o INSERT ficaria para o commit, depois de o movimento publicar os eventos no broker
        Reposicao reposicao = reposicaoRepository.saveAndFlush(new Reposicao(chave, produtoId, quantidade, justificativa,
                usuario, LocalDateTime.now(BusinessTime.ZONE)));

        MovimentoEstoqueDTO entrada = new MovimentoEstoqueDTO();
        entrada.setTipoMovimentacao(TipoMovimentacao.ENTRADA);
        entrada.setProdutoId(produtoId);
        entrada.setQuantidadeMovimentada(quantidade);
        reposicao.setMovimentoId(movimentoEstoqueService.criarNaHora(entrada, usuario).getId());

        return paraDTO(reposicao, false);
    }

    private ReposicaoDTO repetir(Reposicao anterior, Long produtoId, Integer quantidade) {
        if (!anterior.getProdutoId().equals(produtoId) || !anterior.getQuantidade().equals(quantidade)) {
            throw new ReposicaoRecusadaException(String.format(
                    "Esta chaveIdempotencia já foi usada para repor %d unidades do produto %d. Nada foi gravado agora; "
                            + "para outra reposição, use uma chave nova.",
                    anterior.getQuantidade(), anterior.getProdutoId()));
        }
        if (!movimentoEstoqueRepository.existsById(anterior.getMovimentoId())) {
            throw new ReposicaoRecusadaException(String.format(
                    "Reposição desfeita: o movimento %d desta chaveIdempotencia foi excluído depois de gravado. Nada foi "
                            + "gravado agora; para repor de novo, use uma chave nova.",
                    anterior.getMovimentoId()));
        }
        return paraDTO(anterior, true);
    }

    private ReposicaoDTO paraDTO(Reposicao reposicao, boolean repetida) {
        SaldoProdutoDTO saldo = produtoService.consultarSaldo(reposicao.getProdutoId());
        return new ReposicaoDTO(reposicao.getMovimentoId(), saldo.produtoId(), saldo.descricao(),
                reposicao.getQuantidade(), saldo.quantidadeEmEstoque(), reposicao.getCriadaEm(), repetida);
    }

    private static String texto(String campo, String valor, int maximo) {
        String limpo = valor.strip();
        if (limpo.isEmpty() || limpo.length() > maximo) {
            throw new ReposicaoRecusadaException(
                    "O campo " + campo + " deve ter de 1 a " + maximo + " caracteres; veio com " + limpo.length() + ".");
        }
        if (limpo.indexOf('\0') >= 0) {
            throw new ReposicaoRecusadaException("O campo " + campo + " não pode ter o caractere nulo.");
        }
        return limpo;
    }
}
