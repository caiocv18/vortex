package br.com.vortex.application.mcp;

import br.com.vortex.application.config.security.AdminOnly;
import br.com.vortex.application.config.security.CanRead;
import br.com.vortex.application.config.security.CanWrite;
import br.com.vortex.application.dto.ConfiguracaoMensageriaDTO;
import br.com.vortex.application.dto.LucroPorProdutoDTO;
import br.com.vortex.application.dto.MovimentoEstoqueDTO;
import br.com.vortex.application.dto.PrevisaoDemandaDTO;
import br.com.vortex.application.dto.ProdutoPorTipoDTO;
import br.com.vortex.application.dto.ReposicaoDTO;
import br.com.vortex.application.dto.SaldoProdutoDTO;
import br.com.vortex.application.exception.ParametroInvalidoException;
import br.com.vortex.application.exception.ReposicaoRecusadaException;
import br.com.vortex.application.exception.ResourceNotFoundException;
import br.com.vortex.application.exception.SaldoAcimaDoMaximoException;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import br.com.vortex.application.service.ConfiguracaoMensageriaService;
import br.com.vortex.application.service.MovimentoEstoqueService;
import br.com.vortex.application.service.PrevisaoDemandaService;
import br.com.vortex.application.service.ProdutoService;
import br.com.vortex.application.service.RelatorioService;
import br.com.vortex.application.service.ReposicaoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * As tools que o servidor MCP publica em {@code /mcp}: seis de leitura (ADR 0015) e a que repõe estoque (ADR 0016).
 *
 * <p>Os services não têm {@code @PreAuthorize}, então a autorização mora aqui: {@link CanRead} na classe vale para
 * toda tool nova, {@link AdminOnly} restringe a que a REST também restringe, e a que grava leva {@link CanWrite}: sem
 * anotação própria, ela abriria para VIEWER. A matriz está em
 * docs/security/roles.md e o {@code VortexMcpServerIntegrationTest} a confere. A classe não pode ser final nem ter
 * tool não pública: a anotação só vale pelo proxy.
 */
@Slf4j
@Component
@CanRead
@RequiredArgsConstructor
public class VortexMcpTools {

    static final int LIMITE_PADRAO = 20;
    static final int LIMITE_MAXIMO = 50;

    private final ProdutoService produtoService;
    private final MovimentoEstoqueService movimentoEstoqueService;
    private final RelatorioService relatorioService;
    private final PrevisaoDemandaService previsaoDemandaService;
    private final ConfiguracaoMensageriaService configuracaoMensageriaService;
    private final ReposicaoService reposicaoService;

    @McpTool(name = "consultar_saldo", title = "Consultar saldo",
            description = "Saldo atual de um produto, em unidades, lido do banco na hora. "
                    + "Erro se o produto não existir.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public SaldoProdutoDTO consultarSaldo(
            @McpToolParam(description = "Id do produto") Long produtoId) {
        return executar("consultar_saldo", () -> produtoService.consultarSaldo(produtoId));
    }

    @McpTool(name = "listar_movimentos", title = "Listar movimentos",
            description = "Movimentos de estoque, do mais recente para o mais antigo: no máximo 50 por chamada, sem "
                    + "página seguinte; 'total' diz quantos o filtro encontrou. Quantidade em unidades, valorVenda em "
                    + "reais por unidade (nulo em ENTRADA), datas no fuso America/Sao_Paulo.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public Movimentos listarMovimentos(
            @McpToolParam(required = false, description = "Trecho da descrição do produto, sem diferenciar "
                    + "maiúsculas. Sem ele, todos os produtos") String q,
            @McpToolParam(required = false, description = "ENTRADA ou SAIDA. Sem ele, os dois") TipoMovimentacao tipo,
            @McpToolParam(required = false, description = "Quantos movimentos trazer, de 1 a 50; o que passar disso "
                    + "é ajustado para a faixa. Padrão 20") Integer limite) {
        return executar("listar_movimentos", () -> {
            int tamanho = limite == null ? LIMITE_PADRAO : Math.clamp(limite, 1, LIMITE_MAXIMO);
            Page<MovimentoEstoqueDTO> pagina = movimentoEstoqueService.buscar(
                    q, tipo, PageRequest.of(0, tamanho, Sort.by(Sort.Direction.DESC, "dataMovimento")));
            return new Movimentos(pagina.getTotalElements(), pagina.getContent());
        });
    }

    @McpTool(name = "relatorio_produtos_por_tipo", title = "Relatório de produtos por tipo",
            description = "Produtos de um tipo, com o saldo em unidades e 'totalSaidas', que é o número de movimentos "
                    + "de saída de todo o histórico, não de unidades. Traz todos os produtos do tipo. Erro se o tipo "
                    + "não existir.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public ProdutosPorTipo relatorioProdutosPorTipo(
            @McpToolParam(description = "Id do tipo de produto") Long tipoProdutoId) {
        return executar("relatorio_produtos_por_tipo",
                () -> new ProdutosPorTipo(relatorioService.gerarRelatorioProdutosPorTipo(tipoProdutoId)));
    }

    @McpTool(name = "relatorio_lucro_por_produto", title = "Relatório de lucro por produto",
            description = "Unidades vendidas, receita e lucro em reais de cada produto, em todo o histórico. A receita "
                    + "usa o preço de cada venda, e o lucro usa o custo atual do fornecedor, não o da época da venda. "
                    + "Traz todos os produtos, sem limite, inclusive os que nunca venderam (zero).",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public Lucros relatorioLucroPorProduto() {
        return executar("relatorio_lucro_por_produto",
                () -> new Lucros(relatorioService.gerarRelatorioLucroPorProduto()));
    }

    @McpTool(name = "prever_demanda", title = "Prever demanda",
            description = "Demanda diária prevista de um produto, em unidades por dia: a média das saídas dos últimos "
                    + "28 dias corridos (fonte=media_movel). Confira 'saidasNaJanela', 'primeiraSaida' e "
                    + "'ultimaSaida' antes de usar: sem saída na janela a média é 0, o que não prova falta de "
                    + "demanda, e uma carga de vendas antigas registrada de uma vez cai toda no dia da carga e infla "
                    + "a média. Datas no fuso America/Sao_Paulo. Erro se o produto não existir.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public PrevisaoDemandaDTO preverDemanda(
            @McpToolParam(description = "Id do produto") Long produtoId) {
        return executar("prever_demanda", () -> previsaoDemandaService.prever(produtoId));
    }

    @AdminOnly
    @McpTool(name = "status_filas", title = "Status das filas",
            description = "A mensageria com que a aplicação subiu: 'brokerEmUso' é quem publica os eventos de estoque "
                    + "(NoOp quando ninguém publica), e as flags dizem se RabbitMQ, Kafka e SQS estão ligados. É "
                    + "configuração: não testa a conexão nem conta mensagens. Só para ADMIN.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public ConfiguracaoMensageriaDTO statusFilas() {
        return executar("status_filas", configuracaoMensageriaService::ler);
    }

    @CanWrite
    @McpTool(name = "propor_reposicao", title = "Propor reposição",
            description = "Registra na hora uma ENTRADA de estoque: o saldo do produto sobe assim que a tool responde, "
                    + "sem aprovação do lado de cá. Use uma chaveIdempotencia nova para cada reposição e repita a "
                    + "mesma chave quando não souber se a chamada anterior chegou: a repetição devolve o mesmo "
                    + "movimento, com 'repetida' verdadeiro, e não soma de novo. A mesma chave com outro produto ou "
                    + "outra quantidade é recusada. 'quantidade' é a da reposição e 'saldoAtual' o de agora, em "
                    + "unidades. Há um teto de unidades por chamada (1000 por padrão).",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true, idempotentHint = true,
                    openWorldHint = false))
    public ReposicaoDTO proporReposicao(
            @McpToolParam(description = "Id do produto") Long produtoId,
            @McpToolParam(description = "Unidades a repor, de 1 até o teto") Integer quantidade,
            @McpToolParam(description = "Por que repor, em até 500 caracteres; fica gravada") String justificativa,
            @McpToolParam(description = "Identificador único desta reposição, até 100 caracteres, como um UUID")
            String chaveIdempotencia) {
        String usuario = SecurityContextHolder.getContext().getAuthentication().getName();
        return executar("propor_reposicao",
                () -> reposicaoService.repor(produtoId, quantidade, justificativa, chaveIdempotencia, usuario));
    }

    /**
     * O Spring AI manda ao cliente a mensagem da exceção e a da causa raiz, sem passar pelo
     * {@code GlobalExceptionHandler}. Só passam as mensagens escritas para o cliente, as das exceções do primeiro
     * {@code catch}; das outras vai um id, e o detalhe fica no log.
     */
    private static <T> T executar(String tool, Supplier<T> acao) {
        try {
            return acao.get();
        } catch (ResourceNotFoundException | ReposicaoRecusadaException | ParametroInvalidoException
                 | SaldoAcimaDoMaximoException e) {
            throw e;
        } catch (RuntimeException e) {
            String erroId = UUID.randomUUID().toString();
            log.error("Falha na tool MCP {} - ID: {}", tool, erroId, e);
            // Sem a causa de propósito: o Spring AI mostraria a mensagem dela ao cliente
            throw new IllegalStateException("Erro interno ao executar a tool. ID do erro: " + erroId);
        }
    }

    /** Envelope: a raiz do resultado é um objeto, não uma lista. */
    public record Movimentos(long total, List<MovimentoEstoqueDTO> movimentos) {
    }

    /** Envelope do relatório por tipo. */
    public record ProdutosPorTipo(List<ProdutoPorTipoDTO> produtos) {
    }

    /** Envelope do relatório de lucro. */
    public record Lucros(List<LucroPorProdutoDTO> produtos) {
    }
}
