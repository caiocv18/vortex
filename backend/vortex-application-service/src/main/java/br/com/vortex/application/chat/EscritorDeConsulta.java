package br.com.vortex.application.chat;

import net.sf.jsqlparser.expression.Alias;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.CaseExpression;
import net.sf.jsqlparser.expression.CastExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExtractExpression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.NotExpression;
import net.sf.jsqlparser.expression.SignedExpression;
import net.sf.jsqlparser.expression.WhenClause;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.ExistsExpression;
import net.sf.jsqlparser.expression.operators.relational.ExpressionList;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.WithItem;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Escreve de novo a consulta que o parser leu, pedaço por pedaço, e recusa o que não estiver nas listas daqui.
 *
 * <p>As tabelas e as colunas são conferidas contra o que cada trecho enxerga, como o banco faz. Não é só para o erro
 * sair mais claro: no PostgreSQL {@code m.row_to_json} chama a função quando {@code m} não tem essa coluna, e
 * {@code current_user} é uma função sem parênteses. Sem conferir a coluna, a lista de funções não seria fechada.
 */
final class EscritorDeConsulta {

    private static final Set<String> FUNCOES = Set.of("count", "sum", "avg", "min", "max", "coalesce", "nullif",
            "round", "abs", "ceil", "floor", "greatest", "least", "lower", "upper", "length", "date_trunc", "to_char",
            "now");

    /**
     * Sem o {@code ||}: repetido num WITH atrás do outro, ele dobra o texto a cada passo, até 1 GB por valor na memória do
     * banco. O {@code *} dobra os dígitos do mesmo jeito, mas o {@code numeric} para em 131.072 antes da vírgula. Quem
     * limita o tamanho da resposta é a conexão ({@link ChatDataSourceConfig}), não esta lista.
     */
    private static final Set<String> OPERADORES = Set.of("+", "-", "*", "/", "%", "=", "<>", "!=", "<", "<=",
            ">", ">=", "AND", "OR", "LIKE", "ILIKE");

    /** Sem aspas nem acento, e nenhum dos que o PostgreSQL lê como chamada de função mesmo sem parênteses. */
    private static final Pattern NOME = Pattern.compile(
            "(?i)(?!(?:current_\\w+|session_user|system_user|user|localtime|localtimestamp)$)[a-z_][a-z0-9_]*");

    private static final Set<String> CONSTANTES = Set.of("null", "true", "false", "current_date", "current_timestamp");

    private static final Pattern NUMERO = Pattern.compile("\\d+(?:\\.\\d+)?");

    /** Entre aspas simples e sem prefixo, porque um {@code E'...'} muda a leitura do que vem dentro. */
    private static final Pattern TEXTO = Pattern.compile(
            "(?i)(?:(?:DATE|TIMESTAMP|INTERVAL) )?'[^'\\x00]*+(?:''[^'\\x00]*+)*+'");

    private static final Pattern OPERACAO = Pattern.compile("(?:UNION|INTERSECT|EXCEPT)(?: ALL)?");

    private static final Set<String> TIPOS = Set.of("text", "integer", "bigint", "date", "timestamp", "numeric");

    private static final Pattern NUMERIC_COM_PRECISAO = Pattern.compile("(?i)numeric ?\\(\\d+(?:, ?\\d+)?\\)");

    private static final String TRECHO_FORA_DA_LISTA = "trecho fora da lista: ";

    /** Cada pedaço é uma chamada dentro da outra, e a pilha do modo leve tem 512 KB. */
    static final int PEDACOS_NO_MAXIMO = 400;

    /** Chave, entre as tabelas de um trecho, das colunas que ele devolve: o ORDER BY as enxerga pelo nome. */
    private static final String SAIDA = "";

    private final Escopo raiz = new Escopo(null);
    private int pedacos;

    EscritorDeConsulta(Map<String, Set<String>> views) {
        raiz.origens.putAll(views);
    }

    String escrever(Select select) {
        return consulta(select, raiz).sql();
    }

    /** Um SELECT inteiro: o WITH, o corpo e o que vem depois dele. */
    private Consulta consulta(Select select, Escopo externo) {
        Escopo comWith = new Escopo(externo);
        Escopo escopo = new Escopo(comWith);
        String with = with(select.getWithItemsList(), comWith);
        Consulta corpo = switch (select) {
            case PlainSelect simples -> simples(simples, escopo);
            case SetOperationList uniao -> uniao(uniao, escopo);
            case ParenthesedSelect dentro -> consulta(dentro.getSelect(), escopo).entreParenteses();
            default -> throw new ConsultaRecusadaException(TRECHO_FORA_DA_LISTA + select);
        };
        escopo.tabelas.put(SAIDA, corpo.colunas());
        StringBuilder sql = new StringBuilder(with).append(corpo.sql());
        if (select.getOrderByElements() != null) {
            sql.append(" ORDER BY ").append(select.getOrderByElements().stream()
                    .map(item -> ordem(item, escopo)).collect(Collectors.joining(", ")));
        }
        if (select.getLimit() != null) {
            sql.append(" LIMIT ").append(expressao(select.getLimit().getRowCount(), escopo));
        }
        if (select.getOffset() != null) {
            sql.append(" OFFSET ").append(expressao(select.getOffset().getOffset(), escopo));
        }
        return new Consulta(sql.toString(), corpo.colunas());
    }

    private String with(List<WithItem<?>> itens, Escopo escopo) {
        if (itens == null) {
            return "";
        }
        return itens.stream().map(item -> {
            // No PostgreSQL um DELETE ... RETURNING também pode ser um item do WITH
            if (!(item.getParenthesedStatement() instanceof ParenthesedSelect corpo)) {
                throw new ConsultaRecusadaException("o WITH só aceita SELECT");
            }
            Consulta consulta = consulta(corpo, escopo);
            String nome = nome(item.getAliasName());
            // Só agora: um item enxerga os anteriores, nunca a si mesmo
            escopo.origens.put(minusculas(nome), consulta.colunas());
            return nome + " AS " + consulta.sql();
        }).collect(Collectors.joining(", ", "WITH ", " "));
    }

    private Consulta uniao(SetOperationList uniao, Escopo escopo) {
        List<Consulta> partes = uniao.getSelects().stream().map(parte -> consulta(parte, escopo)).toList();
        StringBuilder sql = new StringBuilder(partes.getFirst().sql());
        for (int i = 1; i < partes.size(); i++) {
            sql.append(' ').append(conferido(OPERACAO, uniao.getOperations().get(i - 1), TRECHO_FORA_DA_LISTA))
                    .append(' ').append(partes.get(i).sql());
        }
        return new Consulta(sql.toString(), partes.getFirst().colunas());
    }

    private Consulta simples(PlainSelect select, Escopo escopo) {
        if (select.getFromItem() == null) {
            throw new ConsultaRecusadaException("a consulta precisa de um FROM com uma das views");
        }
        StringBuilder from = new StringBuilder(" FROM ").append(origem(select.getFromItem(), escopo));
        if (select.getJoins() != null) {
            select.getJoins().forEach(join -> from.append(juncao(join, escopo)));
        }
        Set<String> colunas = new HashSet<>();
        String itens = select.getSelectItems().stream().map(item -> {
            String sql = expressao(item.getExpression(), escopo) + apelido(item.getAlias());
            colunas.addAll(saida(item, escopo));
            return sql;
        }).collect(Collectors.joining(", "));
        // O GROUP BY também aceita o nome de uma coluna de saída
        escopo.tabelas.put(SAIDA, colunas);

        StringBuilder sql = new StringBuilder("SELECT ").append(select.getDistinct() == null ? "" : "DISTINCT ")
                .append(itens).append(from);
        if (select.getWhere() != null) {
            sql.append(" WHERE ").append(expressao(select.getWhere(), escopo));
        }
        if (select.getGroupBy() != null) {
            sql.append(" GROUP BY ").append(expressao(select.getGroupBy().getGroupByExpressionList(), escopo));
        }
        if (select.getHaving() != null) {
            sql.append(" HAVING ").append(expressao(select.getHaving(), escopo));
        }
        return new Consulta(sql.toString(), colunas);
    }

    /** Uma tabela do FROM. Daqui em diante o trecho enxerga as colunas dela. */
    private String origem(FromItem item, Escopo escopo) {
        Consulta origem = switch (item) {
            case Table tabela -> {
                String nome = tabela.getFullyQualifiedName();
                yield new Consulta(nome, escopo.origem(nome));
            }
            // A subconsulta enxerga o WITH e o que está em volta, não as vizinhas de FROM
            case ParenthesedSelect dentro -> consulta(dentro, escopo.externo);
            default -> throw new ConsultaRecusadaException("o FROM só aceita as views e subconsultas: " + item);
        };
        String apelido = apelido(item.getAlias());
        String nome = item.getAlias() == null ? origem.sql() : item.getAlias().getName();
        escopo.tabelas.put(minusculas(nome), origem.colunas());
        return origem.sql() + apelido;
    }

    private String juncao(Join join, Escopo escopo) {
        String tabela = origem(join.getFromItem(), escopo);
        if (join.isSimple()) {
            return ", " + tabela;
        }
        StringBuilder sql = new StringBuilder(" ")
                .append(join.isInner() ? "INNER " : "")
                .append(join.isLeft() ? "LEFT " : "")
                .append(join.isRight() ? "RIGHT " : "")
                .append(join.isFull() ? "FULL " : "")
                .append(join.isOuter() ? "OUTER " : "")
                .append(join.isCross() ? "CROSS " : "")
                .append("JOIN ").append(tabela);
        join.getOnExpressions().forEach(condicao -> sql.append(" ON ").append(expressao(condicao, escopo)));
        if (!join.getUsingColumns().isEmpty()) {
            sql.append(" USING (").append(lista(join.getUsingColumns(), escopo)).append(')');
        }
        return sql.toString();
    }

    /** Os nomes que um item do SELECT dá a quem usa a consulta como tabela, ou ao ORDER BY dela. */
    private static Set<String> saida(SelectItem<?> item, Escopo escopo) {
        if (item.getAlias() != null) {
            return Set.of(minusculas(item.getAlias().getName()));
        }
        return switch (item.getExpression()) {
            case Column coluna -> Set.of(minusculas(coluna.getColumnName()));
            case AllTableColumns todas -> escopo.colunasDe(todas.getTable());
            case AllColumns _ -> escopo.colunasDaqui();
            default -> Set.of();
        };
    }

    private String ordem(OrderByElement item, Escopo escopo) {
        String sentido = "";
        if (!item.isAsc()) {
            sentido = " DESC";
        } else if (item.isAscDescPresent()) {
            sentido = " ASC";
        }
        String nulos = item.getNullOrdering() == null ? "" : " " + item.getNullOrdering().name().replace('_', ' ');
        return expressao(item.getExpression(), escopo) + sentido + nulos;
    }

    private String expressao(Expression expressao, Escopo escopo) {
        pedacos++;
        if (pedacos > PEDACOS_NO_MAXIMO) {
            throw new ConsultaRecusadaException("a consulta é grande demais");
        }
        return switch (expressao) {
            case Column coluna -> coluna(coluna, escopo);
            case AllTableColumns todas -> {
                // Só para recusar a tabela que não está no FROM
                escopo.colunasDe(todas.getTable());
                yield todas.getTable().getFullyQualifiedName() + ".*";
            }
            case AllColumns _ -> "*";
            case Function funcao -> funcao(funcao, escopo);
            case Select dentro -> consulta(dentro, escopo).sql();
            case ParenthesedExpressionList<?> itens -> "(" + lista(itens, escopo) + ")";
            case ExpressionList<?> itens -> lista(itens, escopo);
            case SignedExpression comSinal when OPERADORES.contains(String.valueOf(comSinal.getSign())) ->
                    comSinal.getSign() + expressao(comSinal.getExpression(), escopo);
            case NotExpression negada -> "NOT " + expressao(negada.getExpression(), escopo);
            case CaseExpression caso -> caso(caso, escopo);
            case CastExpression conversao -> conversao(conversao, escopo);
            case ExtractExpression parte ->
                    "EXTRACT(" + nome(parte.getName()) + " FROM " + expressao(parte.getExpression(), escopo) + ")";
            case ExistsExpression existe ->
                    existe.getStringExpression() + " " + expressao(existe.getRightExpression(), escopo);
            case IsNullExpression nulo ->
                    expressao(nulo.getLeftExpression(), escopo) + " IS " + nao(nulo.isNot()) + "NULL";
            case InExpression em -> expressao(em.getLeftExpression(), escopo) + " " + nao(em.isNot()) + "IN "
                    + expressao(em.getRightExpression(), escopo);
            case Between entre -> expressao(entre.getLeftExpression(), escopo) + " " + nao(entre.isNot()) + "BETWEEN "
                    + expressao(entre.getBetweenExpressionStart(), escopo) + " AND "
                    + expressao(entre.getBetweenExpressionEnd(), escopo);
            case BinaryExpression conta when OPERADORES.contains(conta.getStringExpression()) ->
                    expressao(conta.getLeftExpression(), escopo) + " "
                            + nao(conta instanceof LikeExpression como && como.isNot())
                            + conta.getStringExpression() + " " + expressao(conta.getRightExpression(), escopo);
            default -> literal(expressao.toString());
        };
    }

    /** O que não é de nenhum tipo conhecido só passa se o texto inteiro for um número, um texto ou uma constante. */
    private static String literal(String texto) {
        if (CONSTANTES.contains(minusculas(texto)) || NUMERO.matcher(texto).matches()) {
            return texto;
        }
        return conferido(TEXTO, texto, TRECHO_FORA_DA_LISTA);
    }

    private String lista(List<? extends Expression> itens, Escopo escopo) {
        return itens.stream().map(item -> expressao(item, escopo)).collect(Collectors.joining(", "));
    }

    private static String coluna(Column coluna, Escopo escopo) {
        Table tabela = coluna.getTable();
        Set<String> conhecidas = tabela == null ? escopo.todasAsColunas() : escopo.colunasDe(tabela);
        String nome = coluna.getColumnName();
        if (!conhecidas.contains(minusculas(nome))) {
            throw new ConsultaRecusadaException("coluna desconhecida: " + coluna);
        }
        return tabela == null ? nome : tabela.getFullyQualifiedName() + "." + nome;
    }

    private String funcao(Function funcao, Escopo escopo) {
        if (!FUNCOES.contains(minusculas(funcao.getName()))) {
            throw new ConsultaRecusadaException("função fora da lista: " + funcao.getName());
        }
        String argumentos = funcao.getParameters() == null ? "" : lista(funcao.getParameters(), escopo);
        return funcao.getName() + "(" + (funcao.isDistinct() ? "DISTINCT " : "") + argumentos + ")";
    }

    private String caso(CaseExpression caso, Escopo escopo) {
        StringBuilder sql = new StringBuilder("CASE ");
        if (caso.getSwitchExpression() != null) {
            sql.append(expressao(caso.getSwitchExpression(), escopo)).append(' ');
        }
        for (WhenClause quando : caso.getWhenClauses()) {
            sql.append("WHEN ").append(expressao(quando.getWhenExpression(), escopo))
                    .append(" THEN ").append(expressao(quando.getThenExpression(), escopo)).append(' ');
        }
        if (caso.getElseExpression() != null) {
            sql.append("ELSE ").append(expressao(caso.getElseExpression(), escopo)).append(' ');
        }
        return sql.append("END").toString();
    }

    private String conversao(CastExpression conversao, Escopo escopo) {
        String valor = expressao(conversao.getLeftExpression(), escopo);
        String tipo = Objects.toString(conversao.getColDataType());
        if (!TIPOS.contains(minusculas(tipo))) {
            conferido(NUMERIC_COM_PRECISAO, tipo, "tipo fora da lista: ");
        }
        return conversao.keyword == null ? valor + "::" + tipo : "CAST(" + valor + " AS " + tipo + ")";
    }

    private static String apelido(Alias apelido) {
        if (apelido == null) {
            return "";
        }
        return (apelido.isUseAs() ? " AS " : " ") + nome(apelido.getName());
    }

    private static String nome(String nome) {
        return conferido(NOME, nome, "nome recusado: ");
    }

    private static String conferido(Pattern permitido, Object pedaco, String motivo) {
        String texto = Objects.toString(pedaco);
        if (!permitido.matcher(texto).matches()) {
            throw new ConsultaRecusadaException(motivo + texto);
        }
        return texto;
    }

    private static String nao(boolean negado) {
        return negado ? "NOT " : "";
    }

    private static String minusculas(String nome) {
        return nome.toLowerCase(Locale.ROOT);
    }

    /** Um SELECT já conferido: o texto dele e os nomes das colunas que devolve. */
    private record Consulta(String sql, Set<String> colunas) {

        Consulta entreParenteses() {
            return new Consulta("(" + sql + ")", colunas);
        }
    }

    /** O que um trecho enxerga, e por fora dele o que enxerga o trecho em volta. */
    private static final class Escopo {

        /** O que pode aparecer num FROM: as views, na raiz, e os itens do WITH. */
        private final Map<String, Set<String>> origens = new HashMap<>();
        /** O que já apareceu no FROM deste trecho, pelo apelido. */
        private final Map<String, Set<String>> tabelas = new HashMap<>();
        private final Escopo externo;

        private Escopo(Escopo externo) {
            this.externo = externo;
        }

        private Set<String> origem(String nome) {
            for (Escopo escopo = this; escopo != null; escopo = escopo.externo) {
                Set<String> colunas = escopo.origens.get(minusculas(nome));
                if (colunas != null) {
                    return colunas;
                }
            }
            throw new ConsultaRecusadaException("tabela fora da lista: " + nome);
        }

        private Set<String> colunasDe(Table tabela) {
            String nome = tabela.getFullyQualifiedName();
            for (Escopo escopo = this; escopo != null; escopo = escopo.externo) {
                Set<String> colunas = escopo.tabelas.get(minusculas(nome));
                if (colunas != null) {
                    return colunas;
                }
            }
            throw new ConsultaRecusadaException("tabela fora do FROM: " + nome);
        }

        private Set<String> colunasDaqui() {
            return tabelas.values().stream().flatMap(Set::stream).collect(Collectors.toSet());
        }

        private Set<String> todasAsColunas() {
            Set<String> todas = new HashSet<>();
            for (Escopo escopo = this; escopo != null; escopo = escopo.externo) {
                todas.addAll(escopo.colunasDaqui());
            }
            return todas;
        }
    }
}
