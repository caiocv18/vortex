package br.com.vortex.application.chat;

import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.Select;

import java.math.BigInteger;
import java.util.Map;
import java.util.Set;

/**
 * A primeira das duas travas do chat do estoque (ADR 0021): recusa, antes do banco, o que não for um {@code SELECT} só
 * sobre as {@link #VIEWS}. A segunda é o role {@code vortex_chat_ro}, que só lê essas views.
 *
 * <p>Tudo aqui é lista do que pode, nunca do que não pode: {@code set_config} e {@code pg_sleep} também são
 * {@code SELECT}, e uma lista de proibidos esqueceria o próximo. O texto que sai não é o que entrou: é o que o
 * {@link EscritorDeConsulta} escreveu com os pedaços que reconheceu.
 */
public class SqlGuard {

    static final int TAMANHO_MAXIMO = 2_000;
    static final int LINHAS_NO_MAXIMO = 100;

    private static final String PRODUTO_ID = "produto_id";

    /** As views da V7 e as colunas de cada uma. Mudou a view, muda aqui. */
    static final Map<String, Set<String>> VIEWS = Map.of(
            "v_saldo_produto", Set.of(PRODUTO_ID, "descricao", "tipo_produto", "valor_fornecedor",
                    "quantidade_em_estoque"),
            "v_movimentos", Set.of("movimento_id", "data_movimento", "tipo_movimentacao", "quantidade_movimentada",
                    "valor_venda", PRODUTO_ID, "produto_descricao"),
            "v_lucro_produto", Set.of(PRODUTO_ID, "descricao", "total_unidades_vendidas", "receita_total",
                    "lucro_total"));

    /**
     * Confere a consulta e devolve a que pode ir ao banco.
     *
     * @param sql texto escrito por quem pergunta ou por um modelo
     * @return a mesma consulta, com {@code LIMIT} de no máximo {@value #LINHAS_NO_MAXIMO}
     * @throws ConsultaRecusadaException se algum pedaço dela estiver fora das listas
     */
    public String validar(String sql) {
        if (sql == null || sql.isBlank()) {
            throw new ConsultaRecusadaException("a consulta está vazia");
        }
        if (sql.length() > TAMANHO_MAXIMO) {
            throw new ConsultaRecusadaException("a consulta passa de " + TAMANHO_MAXIMO + " caracteres");
        }
        if (sql.contains("--") || sql.contains("/*")) {
            throw new ConsultaRecusadaException("a consulta não pode ter comentário");
        }
        // Para o PostgreSQL '\' é um literal inteiro. Quem lê a barra como escape acha que ele continua, e deixaria
        // passar como texto o que o banco executa
        if (sql.contains("\\")) {
            throw new ConsultaRecusadaException("a consulta não pode ter barra invertida");
        }
        if (!(ler(sql) instanceof Select select)) {
            throw new ConsultaRecusadaException("só SELECT é permitido");
        }
        limitar(select);
        String escrita = new EscritorDeConsulta(VIEWS).escrever(select);
        // O escritor só escreve o que conhece. O que o parser leu e ele deixou de fora aparece como diferença, e uma
        // cláusula ignorada em silêncio mudaria a resposta
        if (!semEspacos(escrita).equalsIgnoreCase(semEspacos(select.toString()))) {
            throw new ConsultaRecusadaException("a consulta usa uma cláusula que o guard não conhece");
        }
        return escrita;
    }

    private static Statement ler(String sql) {
        Statements comandos;
        try {
            // Não o parse: ele devolve o primeiro comando e descarta em silêncio o que vier depois do ponto e vírgula
            comandos = CCJSqlParserUtil.parseStatements(sql);
        } catch (JSQLParserException ilegivel) {
            throw new ConsultaRecusadaException("não consegui ler a consulta", ilegivel);
        }
        if (comandos.size() != 1) {
            throw new ConsultaRecusadaException("a consulta tem de ser um comando só");
        }
        return comandos.getFirst();
    }

    private static void limitar(Select select) {
        if (select.getLimit() == null) {
            select.setLimit(new Limit());
        }
        boolean pequeno = select.getLimit().getRowCount() instanceof LongValue linhas
                && linhas.getBigIntegerValue().compareTo(BigInteger.valueOf(LINHAS_NO_MAXIMO)) <= 0;
        if (!pequeno) {
            select.getLimit().setRowCount(new LongValue(LINHAS_NO_MAXIMO));
        }
    }

    private static String semEspacos(String texto) {
        return texto.replaceAll("\\s+", "");
    }
}
