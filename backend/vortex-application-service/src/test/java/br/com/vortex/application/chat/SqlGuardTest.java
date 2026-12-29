package br.com.vortex.application.chat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.FieldSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * O que o {@link SqlGuard} deixa passar e o que ele recusa, sem banco. Cada recusa confere o motivo: sem isso, um erro
 * de sintaxe no próprio teste passaria por recusa.
 */
class SqlGuardTest {

    /**
     * Consultas como as que respondem perguntas sobre o estoque. O {@link ChatSomenteLeituraPostgresIntegrationTest}
     * roda cada uma no PostgreSQL, antes e depois do guard.
     */
    static final List<String> CONSULTAS_VALIDAS = List.of(
            "SELECT * FROM v_saldo_produto ORDER BY produto_id",
            "SELECT v_saldo_produto.descricao FROM v_saldo_produto WHERE quantidade_em_estoque < 5 ORDER BY 1",
            """
            SELECT m.produto_descricao, SUM(m.quantidade_movimentada) AS unidades
              FROM v_movimentos m
             WHERE m.tipo_movimentacao = 'SAIDA' AND m.data_movimento >= DATE '2023-01-01'
             GROUP BY m.produto_descricao
            HAVING SUM(m.quantidade_movimentada) > 1
             ORDER BY unidades DESC NULLS LAST, m.produto_descricao ASC
             LIMIT 5 OFFSET 1""",
            """
            SELECT date_trunc('month', data_movimento)::date AS mes, COUNT(*) total, COUNT(DISTINCT produto_id),
                   CAST(AVG(valor_venda) AS NUMERIC(10, 2)) AS media
              FROM v_movimentos GROUP BY mes ORDER BY mes""",
            """
            SELECT s.descricao, COALESCE(l.lucro_total, 0) / NULLIF(s.quantidade_em_estoque, 0) AS razao
              FROM v_saldo_produto s LEFT OUTER JOIN v_lucro_produto l ON l.produto_id = s.produto_id
             WHERE NOT (s.tipo_produto IN ('Livros', 'Roupas') OR s.descricao NOT ILIKE '%o%')
             ORDER BY s.descricao""",
            """
            SELECT descricao FROM v_saldo_produto s
             WHERE NOT EXISTS (SELECT 1 FROM v_movimentos m
                                WHERE m.produto_id = s.produto_id AND m.data_movimento > CURRENT_DATE - INTERVAL '30 days')
             ORDER BY descricao""",
            """
            WITH vendas AS (SELECT produto_id, SUM(quantidade_movimentada) AS unidades FROM v_movimentos
                             WHERE tipo_movimentacao = 'SAIDA' GROUP BY produto_id),
                 maiores AS (SELECT * FROM vendas WHERE unidades >= 3)
            SELECT s.descricao, maiores.unidades FROM maiores INNER JOIN v_saldo_produto s USING (produto_id)
             ORDER BY s.descricao""",
            """
            SELECT x.descricao, x.situacao
              FROM (SELECT s.*, CASE WHEN quantidade_em_estoque = 0 THEN 'zerado'
                                     WHEN quantidade_em_estoque BETWEEN 1 AND 5 THEN 'baixo' ELSE 'ok' END AS situacao
                      FROM v_saldo_produto AS s) x
             WHERE x.situacao <> 'ok' ORDER BY x.descricao""",
            """
            SELECT descricao FROM v_saldo_produto WHERE quantidade_em_estoque > 10
             UNION ALL (SELECT produto_descricao FROM v_movimentos WHERE valor_venda IS NOT NULL ORDER BY 1 LIMIT 3)
             ORDER BY descricao""",
            """
            SELECT DISTINCT CASE tipo_movimentacao WHEN 'SAIDA' THEN -1 END AS sinal, EXTRACT(year FROM data_movimento) AS ano
              FROM v_movimentos RIGHT JOIN v_saldo_produto USING (produto_id) ORDER BY 1, 2""",
            """
            SELECT produto_descricao, ROUND(AVG(quantidade_movimentada * 1.5), 1) AS media FROM v_movimentos
             WHERE produto_descricao LIKE '%a%' AND data_movimento BETWEEN TIMESTAMP '2023-01-01 10:00:00' AND now()
             GROUP BY produto_descricao ORDER BY media, produto_descricao""",
            "SELECT descricao FROM (SELECT descricao FROM v_saldo_produto) WHERE descricao = 'Sofá -> d''água' OR TRUE ORDER BY 1",
            "SELECT a.produto_id FROM v_saldo_produto a FULL JOIN v_lucro_produto b ON a.produto_id = b.produto_id"
                    + " CROSS JOIN (SELECT MAX(movimento_id) AS ultimo FROM v_movimentos) c WHERE c.ultimo <> -(-1) ORDER BY 1",
            "SELECT s.descricao, (SELECT COUNT(*) FROM v_movimentos m WHERE m.produto_id = s.produto_id) FROM v_saldo_produto s"
                    + " WHERE produto_id NOT IN (SELECT produto_id FROM v_lucro_produto WHERE lucro_total IS NULL) ORDER BY 1");

    private final SqlGuard guard = new SqlGuard();

    @Test
    void oSelectSemLimitGanhaUmENaoMudaNoResto() {
        assertThat(guard.validar("select descricao from v_saldo_produto s where s.quantidade_em_estoque < 5;"))
                .isEqualTo("SELECT descricao FROM v_saldo_produto s WHERE s.quantidade_em_estoque < 5 LIMIT 100");
        assertThat(guard.validar("SELECT produto_id FROM v_movimentos UNION SELECT produto_id FROM v_lucro_produto"))
                .isEqualTo("SELECT produto_id FROM v_movimentos UNION SELECT produto_id FROM v_lucro_produto LIMIT 100");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 7, 100})
    void oLimitPequenoFica(int limite) {
        assertThat(guard.validar("SELECT * FROM v_movimentos LIMIT " + limite))
                .isEqualTo("SELECT * FROM v_movimentos LIMIT " + limite);
    }

    @ParameterizedTest
    @ValueSource(strings = {"101", "99999999999999999999", "ALL", "NULL", "(SELECT 5000 FROM v_movimentos)"})
    void oLimitGrandeOuQueNaoENumeroViraCem(String limite) {
        assertThat(guard.validar("SELECT * FROM v_movimentos LIMIT " + limite + " OFFSET 3"))
                .isEqualTo("SELECT * FROM v_movimentos LIMIT 100 OFFSET 3");
    }

    /** O de dentro não conta: quem limita o resultado é o de fora. */
    @Test
    void oLimitDaSubconsultaNaoValePelaConsulta() {
        assertThat(guard.validar("SELECT a.produto_id FROM (SELECT produto_id FROM v_movimentos LIMIT 5) a, v_movimentos b"))
                .endsWith(" LIMIT 5) a, v_movimentos b LIMIT 100");
        assertThat(guard.validar("(SELECT produto_id FROM v_movimentos LIMIT 5000)"))
                .isEqualTo("(SELECT produto_id FROM v_movimentos LIMIT 5000) LIMIT 100");
    }

    @ParameterizedTest
    @FieldSource("CONSULTAS_VALIDAS")
    void aConsultaValidaPassaEOQueSaiTambemEValido(String sql) {
        String escrita = guard.validar(sql);

        assertThat(guard.validar(escrita)).isEqualTo(escrita);
    }

    @ParameterizedTest
    @MethodSource
    void recusa(String sql, String motivo) {
        assertThatThrownBy(() -> guard.validar(sql)).isInstanceOf(ConsultaRecusadaException.class)
                .hasMessageContaining(motivo);
    }

    static Stream<Arguments> recusa() {
        String ilegivel = "não consegui ler";
        String varios = "um comando só";
        String clausula = "cláusula que o guard não conhece";
        return Stream.of(
                // Escrita, e o que não é SELECT
                arguments("DELETE FROM v_movimentos", "só SELECT"),
                arguments("UPDATE v_saldo_produto SET quantidade_em_estoque = 0", "só SELECT"),
                arguments("INSERT INTO v_movimentos SELECT * FROM v_movimentos", "só SELECT"),
                arguments("DROP VIEW v_movimentos", "só SELECT"),
                arguments("SET statement_timeout = 0", "só SELECT"),
                arguments("EXPLAIN SELECT * FROM v_movimentos", "só SELECT"),
                arguments("WITH x AS (DELETE FROM produto RETURNING id) SELECT * FROM x", "WITH só aceita SELECT"),
                arguments("WITH x AS (UPDATE produto SET id = 1 RETURNING id) SELECT * FROM x", "WITH só aceita SELECT"),
                arguments("SELECT descricao INTO copia FROM v_saldo_produto", clausula),
                arguments("SELECT descricao FROM v_saldo_produto FOR UPDATE", clausula),
                // Dois comandos, e o que não se lê
                arguments("SELECT * FROM v_movimentos; DELETE FROM produto", varios),
                arguments("SELECT * FROM v_movimentos; SELECT * FROM v_movimentos", varios),
                arguments("SELECT * FROM v_movimentos\n/\nDELETE FROM produto", varios),
                arguments(";", ilegivel),
                arguments("SELECT * FROM v_movimentos; e mais isto", ilegivel),
                // Para o PostgreSQL, --1 seria um comentário e levaria o LIMIT junto
                arguments("SELECT - -1 FROM v_movimentos", ilegivel),
                arguments("quantos produtos eu tenho?", ilegivel),
                arguments("SELECT " + "(".repeat(900) + "1" + ")".repeat(900) + " FROM v_movimentos", ilegivel),
                // Comentário, e as formas de esconder texto num literal
                arguments("SELECT * FROM v_movimentos -- LIMIT 1", "comentário"),
                arguments("SELECT /* oi */ * FROM v_movimentos", "comentário"),
                arguments("SELECT * FROM v_movimentos WHERE produto_descricao = '\\' OR pg_sleep(5) IS NULL OR 'a' = '\\''",
                        "barra invertida"),
                arguments("SELECT E'a' FROM v_movimentos", "trecho fora da lista: E'a'"),
                arguments("SELECT $$a$$ FROM v_movimentos", "trecho fora da lista: $$a$$"),
                arguments("SELECT * FROM v_movimentos WHERE produto_id = ?", "trecho fora da lista: ?"),
                // Tabela
                arguments("SELECT * FROM produto", "tabela fora da lista: produto"),
                arguments("SELECT * FROM v_movimentos, produto", "tabela fora da lista: produto"),
                arguments("SELECT * FROM v_movimentos JOIN pg_roles ON TRUE", "tabela fora da lista: pg_roles"),
                arguments("SELECT * FROM v_movimentos WHERE produto_id IN (SELECT id FROM produto)", "tabela fora da lista: produto"),
                arguments("SELECT (SELECT MAX(id) FROM produto) FROM v_movimentos", "tabela fora da lista: produto"),
                arguments("SELECT x.id FROM (SELECT id FROM produto) x", "tabela fora da lista: produto"),
                arguments("SELECT descricao FROM v_saldo_produto UNION SELECT descricao FROM produto", "tabela fora da lista: produto"),
                arguments("WITH x AS (SELECT * FROM produto) SELECT * FROM x", "tabela fora da lista: produto"),
                arguments("WITH x AS (SELECT * FROM x) SELECT * FROM x", "tabela fora da lista: x"),
                arguments("SELECT 1 FROM v_movimentos ORDER BY (SELECT 1 FROM produto)", "tabela fora da lista: produto"),
                arguments("SELECT * FROM public.v_movimentos", "tabela fora da lista: public.v_movimentos"),
                arguments("SELECT * FROM \"v_movimentos\"", "tabela fora da lista: \"v_movimentos\""),
                arguments("SELECT * FROM generate_series(1, 1000000)", "FROM só aceita"),
                arguments("TABLE produto", "TABLE produto"),
                arguments("VALUES (1)", "VALUES"),
                arguments("SELECT 1", "FROM"),
                // Função, chamada de todas as formas que o PostgreSQL aceita
                arguments("SELECT pg_sleep(5) FROM v_movimentos", "função fora da lista: pg_sleep"),
                arguments("SELECT set_config('default_transaction_read_only', 'off', false) FROM v_movimentos",
                        "função fora da lista: set_config"),
                arguments("SELECT pg_catalog.count(*) FROM v_movimentos", "função fora da lista: pg_catalog.count"),
                arguments("SELECT \"count\"(*) FROM v_movimentos", "função fora da lista: \"count\""),
                arguments("SELECT COUNT(pg_sleep(5)) FROM v_movimentos", "função fora da lista: pg_sleep"),
                arguments("SELECT * FROM v_movimentos ORDER BY pg_sleep(5)", "função fora da lista: pg_sleep"),
                arguments("SELECT * FROM v_movimentos OFFSET pg_sleep(5)", "função fora da lista: pg_sleep"),
                arguments("SELECT m.row_to_json FROM v_movimentos m", "coluna desconhecida: m.row_to_json"),
                arguments("SELECT current_user FROM v_movimentos", "coluna desconhecida: current_user"),
                arguments("SELECT current_user FROM (SELECT 1 AS current_user FROM v_movimentos) x", "nome recusado: current_user"),
                // Coluna e nome
                arguments("SELECT id FROM v_movimentos", "coluna desconhecida: id"),
                arguments("SELECT v_movimentos.produto_id FROM v_movimentos m", "tabela fora do FROM: v_movimentos"),
                arguments("SELECT x.* FROM v_movimentos m", "tabela fora do FROM: x"),
                arguments("SELECT \"produto_id\" FROM v_movimentos", "coluna desconhecida: \"produto_id\""),
                arguments("SELECT public.v_movimentos.produto_id FROM v_movimentos", "tabela fora do FROM: public.v_movimentos"),
                arguments("SELECT produto_id AS \"Produto\" FROM v_movimentos", "nome recusado: \"Produto\""),
                // Operador, tipo e o que ficou de fora da gramática
                arguments("WITH a AS (SELECT descricao || descricao AS x FROM v_saldo_produto), b AS (SELECT x || x AS x FROM a)"
                        + " SELECT x FROM b", "trecho fora da lista: descricao || descricao"),
                arguments("SELECT * FROM v_movimentos WHERE produto_descricao ~ '(a+)+$'", "trecho fora da lista"),
                arguments("SELECT * FROM v_movimentos WHERE produto_descricao SIMILAR TO 'a'", "trecho fora da lista"),
                arguments("SELECT ~produto_id FROM v_movimentos", "trecho fora da lista: ~produto_id"),
                arguments("SELECT produto_id FROM v_movimentos MINUS SELECT 1 FROM v_movimentos", "trecho fora da lista: MINUS"),
                arguments("SELECT produto_id[pg_sleep(5)] FROM v_movimentos", clausula),
                arguments("SELECT 'pg_authid'::regclass FROM v_movimentos", "tipo fora da lista: regclass"),
                arguments("SELECT CAST(produto_id AS oid) FROM v_movimentos", "tipo fora da lista: oid"),
                arguments("SELECT ROW_NUMBER() OVER (ORDER BY produto_id) FROM v_movimentos", "trecho fora da lista"),
                arguments("SELECT COUNT(*) FILTER (WHERE produto_id = 1) FROM v_movimentos", "trecho fora da lista"),
                // Cláusulas dentro de um trecho que o guard conhece
                arguments("WITH RECURSIVE x AS (SELECT 1 AS n FROM v_movimentos) SELECT * FROM x", clausula),
                arguments("WITH x AS MATERIALIZED (SELECT 1 AS n FROM v_movimentos) SELECT * FROM x", clausula),
                arguments("SELECT * FROM v_movimentos FETCH FIRST 5000 ROWS ONLY", clausula),
                arguments("SELECT * FROM v_movimentos LIMIT 10, 5000", clausula),
                arguments("SELECT DISTINCT ON (produto_id) * FROM v_movimentos", clausula),
                arguments("SELECT * FROM v_movimentos TABLESAMPLE SYSTEM (10)", clausula),
                arguments("SELECT * FROM ONLY v_movimentos", clausula),
                arguments("SELECT * FROM v_movimentos m, LATERAL (SELECT 1 AS n FROM v_saldo_produto) x", clausula),
                arguments("SELECT * FROM v_movimentos NATURAL JOIN v_lucro_produto", clausula),
                arguments("SELECT 1 FROM v_movimentos GROUP BY GROUPING SETS ((produto_id))", clausula),
                arguments("SELECT COUNT(produto_id ORDER BY produto_id) FROM v_movimentos", clausula),
                arguments("SELECT TRY_CAST(produto_id AS text) FROM v_movimentos", clausula));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  \n"})
    void aConsultaVaziaERecusada(String sql) {
        assertThatThrownBy(() -> guard.validar(sql)).isInstanceOf(ConsultaRecusadaException.class)
                .hasMessageContaining("vazia");
    }

    @Test
    void aConsultaLongaERecusadaAntesDeSerLida() {
        String curta = "SELECT * FROM v_movimentos";

        assertThatCode(() -> guard.validar(curta + " ".repeat(SqlGuard.TAMANHO_MAXIMO - curta.length())))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> guard.validar(curta + " ".repeat(SqlGuard.TAMANHO_MAXIMO - curta.length() + 1)))
                .isInstanceOf(ConsultaRecusadaException.class).hasMessageContaining("2000 caracteres");
    }

    /** O maior encadeamento aceito é escrito, relido e comparado com a pilha do modo leve ({@code -Xss512k}). */
    @Test
    void oMaiorEncadeamentoAceitoCabeNaPilha() throws Exception {
        // Cada soma são dois pedaços, e a consulta tem mais dois: o primeiro número e o do LIMIT
        String maior = "SELECT 1" + "+1".repeat(EscritorDeConsulta.PEDACOS_NO_MAXIMO / 2 - 1) + " FROM v_movimentos";
        String[] escrita = new String[1];
        Thread leve = new Thread(null, () -> escrita[0] = guard.validar(maior), "guard-leve", 512L * 1024);

        leve.start();
        leve.join();

        assertThat(escrita[0]).endsWith(" + 1 FROM v_movimentos LIMIT 100");
        assertThatThrownBy(() -> guard.validar(maior.replace(" FROM", "+1 FROM")))
                .isInstanceOf(ConsultaRecusadaException.class).hasMessageContaining("grande demais");
    }
}
