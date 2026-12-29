package br.com.vortex.application.chat;

import br.com.vortex.application.config.PostgresContainerSupport;
import br.com.vortex.application.dto.LucroPorProdutoDTO;
import br.com.vortex.application.service.RelatorioService;
import com.zaxxer.hikari.HikariDataSource;
import org.assertj.core.api.AbstractThrowableAssert;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.FieldSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.registry.HealthContributorRegistry;
import org.springframework.boot.jdbc.health.DataSourceHealthIndicator;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * O chat ligado num PostgreSQL 18 real. O role é criado como o administrador do banco faria (ADR 0021), e as conexões
 * de {@link #comoRole()} não passam pelo guard: elas provam o que o banco segura sozinho.
 *
 * <p>O banco é próprio, como o do {@code PerfProfileSeedTest}, e chega ao Spring já migrado, antes de o role existir.
 * Assim a leitura das views só pode ter vindo do afterMigrate da subida, que não tinha migração a aplicar.
 */
@SpringBootTest(properties = "vortex.chat.enabled=true")
@ActiveProfiles("postgres")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ChatSomenteLeituraPostgresIntegrationTest extends PostgresContainerSupport {

    private static final String BANCO = "vortex_chat";
    /** Sem parâmetros, como a de VORTEX_DB_URL nos exemplos; a do Testcontainers traz um. */
    private static final String URL = POSTGRES.getJdbcUrl()
            .replace("/" + POSTGRES.getDatabaseName(), "/" + BANCO).replaceFirst("\\?.*", "");
    private static final String SENHA = UUID.randomUUID().toString();
    private static final String[] LIMITES_DO_ROLE = {
            "ALTER ROLE vortex_chat_ro SET default_transaction_read_only = on",
            "ALTER ROLE vortex_chat_ro SET statement_timeout = '2s'"};

    /**
     * Cem linhas e centenas de megabytes, com o que o guard aceita: um expoente num texto convertido, e um número que
     * dobra os dígitos a cada passo do WITH, como o {@code ||} dobraria um texto.
     */
    static final List<String> RESPOSTAS_GIGANTES = List.of(
            "SELECT x" + ", x".repeat(29) + " FROM (SELECT '1e131000'::numeric AS x FROM v_movimentos) a, v_movimentos b",
            "WITH a AS (SELECT " + "9".repeat(128) + " AS x FROM v_movimentos LIMIT 1)"
                    + ", b AS (SELECT x*x AS x FROM a LIMIT 1), c AS (SELECT x*x AS x FROM b LIMIT 1)"
                    + ", d AS (SELECT x*x AS x FROM c LIMIT 1), e AS (SELECT x*x AS x FROM d LIMIT 1)"
                    + ", f AS (SELECT x*x AS x FROM e LIMIT 1), g AS (SELECT x*x AS x FROM f LIMIT 1)"
                    + ", h AS (SELECT x*x AS x FROM g LIMIT 1), i AS (SELECT x*x AS x FROM h LIMIT 1)"
                    + " SELECT x" + ",x".repeat(299) + " FROM i, v_movimentos m, v_movimentos n");

    static {
        administrar("CREATE DATABASE " + BANCO);
        Flyway.configure().dataSource(URL, POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration/postgres").load().migrate();
        administrar("CREATE ROLE vortex_chat_ro LOGIN PASSWORD '" + SENHA + "'");
        administrar(LIMITES_DO_ROLE);
    }

    @DynamicPropertySource
    static void banco(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> URL);
        registry.add("VORTEX_CHAT_DB_PASSWORD", () -> SENHA);
    }

    @Autowired
    private ConsultaSomenteLeitura consulta;

    @Autowired
    @Qualifier(ChatDataSourceConfig.DATA_SOURCE)
    private DataSource chat;

    @Autowired
    private DataSource principal;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private RelatorioService relatorios;

    @Autowired
    private HealthContributorRegistry health;

    // As views

    @Test
    void aViewDeLucroRepeteORelatorio() {
        // Um segundo preço no mesmo produto: a receita é a soma do que cada saída vendeu, não o preço de hoje
        jdbc.update("INSERT INTO movimento_estoque VALUES (nextval('movimento_estoque_seq'), now(), 'SAIDA', 3, 99.90, 1)");

        List<LucroPorProdutoDTO> daView = new JdbcTemplate(chat).query(
                "SELECT * FROM v_lucro_produto ORDER BY produto_id",
                (linha, _) -> new LucroPorProdutoDTO(linha.getLong("produto_id"), linha.getString("descricao"),
                        linha.getLong("total_unidades_vendidas"), linha.getBigDecimal("receita_total"),
                        linha.getBigDecimal("lucro_total")));

        assertThat(daView).hasSize(20)
                .usingRecursiveComparison().withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .isEqualTo(relatorios.gerarRelatorioLucroPorProduto());
    }

    @Test
    void asViewsMostramOSaldoEOsMovimentos() {
        assertThat(consulta.executar("SELECT * FROM v_saldo_produto WHERE produto_id = 7")).singleElement()
                .hasToString("{produto_id=7, descricao=Sofá 3 Lugares, tipo_produto=Móveis, valor_fornecedor=1200.00,"
                        + " quantidade_em_estoque=3}");
        assertThat(consulta.executar("SELECT * FROM v_movimentos WHERE movimento_id IN (7, 17) ORDER BY movimento_id"))
                .hasToString("[{movimento_id=7, data_movimento=2023-01-04 10:00:00.0, tipo_movimentacao=ENTRADA,"
                        + " quantidade_movimentada=3, valor_venda=null, produto_id=7, produto_descricao=Sofá 3 Lugares},"
                        + " {movimento_id=17, data_movimento=2023-01-09 14:00:00.0, tipo_movimentacao=SAIDA,"
                        + " quantidade_movimentada=1, valor_venda=1620.00, produto_id=7, produto_descricao=Sofá 3 Lugares}]");
    }

    @Test
    void oGuardConheceAsColunasDasViewsENenhumaOutra() {
        TreeMap<String, List<String>> doBanco = new TreeMap<>();
        jdbc.query("SELECT table_name, column_name FROM information_schema.columns WHERE table_name LIKE 'v\\_%'"
                        + " ORDER BY column_name", linha -> {
            doBanco.computeIfAbsent(linha.getString(1), _ -> new ArrayList<>()).add(linha.getString(2));
        });

        TreeMap<String, List<String>> doGuard = new TreeMap<>();
        SqlGuard.VIEWS.forEach((view, colunas) -> doGuard.put(view, colunas.stream().sorted().toList()));
        assertThat(doBanco).isEqualTo(doGuard);
    }

    // O caminho inteiro: guard e role

    @ParameterizedTest
    @FieldSource("br.com.vortex.application.chat.SqlGuardTest#CONSULTAS_VALIDAS")
    void oGuardNaoMudaARespostaDeUmaConsultaValida(String sql) {
        assertThat(consulta.executar(sql)).isEqualTo(new JdbcTemplate(chat).queryForList(sql));
    }

    @Test
    void aRespostaParaEmCemLinhas() {
        String cruzada = "SELECT a.movimento_id FROM v_movimentos a, v_movimentos b";

        assertThat(new JdbcTemplate(chat).queryForList(cruzada)).hasSizeGreaterThan(100);
        assertThat(consulta.executar(cruzada)).hasSize(100);
    }

    @Test
    void aConsultaRecusadaNaoChegaAoBanco() {
        assertThatThrownBy(() -> consulta.executar("SELECT * FROM produto"))
                .isInstanceOf(ConsultaRecusadaException.class);
    }

    // O que a conexão do chat garante, com o que o administrador do banco fez ou deixou de fazer

    @ParameterizedTest
    @FieldSource("RESPOSTAS_GIGANTES")
    void aRespostaGrandeDemaisERecusadaEAProximaPerguntaResponde(String sql) {
        assertThat(new SqlGuard().validar(sql)).endsWith(" LIMIT 100");

        assertThatThrownBy(() -> consulta.executar(sql)).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("exceeded maxResultBuffer");

        assertThat(consulta.executar("SELECT COUNT(*) AS produtos FROM v_saldo_produto")).hasToString("[{produtos=20}]");
    }

    /** A consulta que falha no meio já mandou linhas ao driver, e ele as somaria às da seguinte na mesma conexão. */
    @Test
    void aConsultaQueFalhaNoMeioNaoPesaNaProximaPergunta() {
        JdbcTemplate jdbcDoChat = new JdbcTemplate(chat);

        assertThatThrownBy(() -> jdbcDoChat.queryForList(
                "SELECT repeat('a', 8000), 1 / (100 - linha) FROM generate_series(1, 100) AS linha"))
                .hasMessageContaining("division by zero");

        assertThat(jdbcDoChat.queryForList("SELECT repeat('a', 3000) FROM generate_series(1, 100)")).hasSize(100);
    }

    /** O que está na URL ganha das propriedades do pool, e a URL é a da aplicação. */
    @Test
    void oTetoDeBytesNaoMudaComOutroNaUrlDoBanco() {
        try (HikariDataSource outro = conectar(URL + "?maxResultBuffer=400M", SENHA)) {
            JdbcTemplate jdbcDoChat = new JdbcTemplate(outro);

            assertThat(jdbcDoChat.queryForObject("SELECT repeat('a', 900000)", String.class)).hasSize(900_000);
            assertThatThrownBy(() -> jdbcDoChat.queryForObject("SELECT repeat('a', 1100000)", String.class))
                    .hasMessageContaining("exceeded maxResultBuffer");
        }
    }

    @Test
    void osLimitesValemMesmoSeOAdministradorEsquecerOsAlterRole() {
        administrar("ALTER ROLE vortex_chat_ro RESET ALL");
        try (HikariDataSource outro = conectar(URL, SENHA)) {
            JdbcTemplate jdbcDoChat = new JdbcTemplate(outro);

            assertThatThrownBy(() -> jdbcDoChat.queryForList("SELECT pg_sleep(5)")).hasMessageContaining("statement timeout");
            assertThatThrownBy(() -> jdbcDoChat.update("UPDATE produto SET quantidade_em_estoque = 0"))
                    .hasMessageContaining("cannot execute UPDATE in a read-only transaction");
        } finally {
            administrar(LIMITES_DO_ROLE);
        }
    }

    @Test
    void oChatNaoPassaDeDuasConexoes() throws SQLException {
        assertThat(chat.unwrap(HikariDataSource.class).getMaximumPoolSize()).isEqualTo(2);
    }

    /** Para o driver, o usuário da URL ganha do que o pool pede: o chat leria tudo, como dono das tabelas. */
    @Test
    void comAsCredenciaisNaUrlDoBancoASubidaPara() {
        String comCredenciais = URL + "?user=" + POSTGRES.getUsername() + "&password=" + POSTGRES.getPassword();

        assertThatThrownBy(() -> subir(comCredenciais, SENHA)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("conectou como " + POSTGRES.getUsername()).hasMessageContaining("VORTEX_DB_URL");
    }

    @Test
    void comASenhaErradaASubidaPara() {
        assertThatThrownBy(() -> subir(URL, "outra-" + SENHA))
                .hasMessageContaining("password authentication failed for user \"vortex_chat_ro\"");
    }

    // O role sozinho, sem o guard

    @Test
    void oRoleSoLeAsTresViews() throws SQLException {
        try (Connection conexao = comoRole(); Statement comando = conexao.createStatement()) {
            comando.executeQuery("SELECT * FROM v_saldo_produto").close();
            comando.executeQuery("SELECT * FROM v_movimentos").close();
            comando.executeQuery("SELECT * FROM v_lucro_produto").close();
            assertQueORoleNaoPode(comando, "SELECT * FROM produto").hasMessageContaining("permission denied for table produto");
        }
        assertThat(jdbc.queryForList("SELECT table_name || ' ' || privilege_type FROM information_schema.role_table_grants"
                + " WHERE grantee = 'vortex_chat_ro' ORDER BY 1", String.class))
                .containsExactly("v_lucro_produto SELECT", "v_movimentos SELECT", "v_saldo_produto SELECT");
    }

    @Test
    void oRoleNaoEscreveNemDepoisDeDesligarOSomenteLeitura() throws SQLException {
        try (Connection conexao = comoRole(); Statement comando = conexao.createStatement()) {
            assertQueORoleNaoPode(comando, "UPDATE produto SET quantidade_em_estoque = 0")
                    .hasMessageContaining("cannot execute UPDATE in a read-only transaction");

            comando.executeQuery("SELECT set_config('default_transaction_read_only', 'off', false)").close();

            assertQueORoleNaoPode(comando, "UPDATE produto SET quantidade_em_estoque = 0")
                    .hasMessageContaining("permission denied for table produto");
            assertQueORoleNaoPode(comando, "DELETE FROM movimento_estoque").hasMessageContaining("permission denied for table");
            assertQueORoleNaoPode(comando, "CREATE TABLE copia (id int)").hasMessageContaining("permission denied for schema");
        }
    }

    @Test
    void aConsultaDemoradaCaiEmDoisSegundos() throws SQLException {
        try (Connection conexao = comoRole(); Statement comando = conexao.createStatement()) {
            long inicio = System.nanoTime();

            assertQueORoleNaoPode(comando, "SELECT pg_sleep(5)").hasMessageContaining("statement timeout");

            assertThat(Duration.ofNanos(System.nanoTime() - inicio))
                    .isBetween(Duration.ofMillis(1_900), Duration.ofSeconds(4));
        }
    }

    /**
     * Por que o role não basta: a sessão pode desligar o próprio limite de tempo e, sem o somente leitura, gravar um
     * objeto grande, que não é de tabela nenhuma. São dois {@code SELECT}, e só o guard os recusa.
     */
    @Test
    void oRoleSozinhoDeixaDesligarOLimiteDeTempoEGravarUmObjetoGrande() throws SQLException {
        String semLimite = "SELECT set_config('statement_timeout', '0', false)";
        String semLeitura = "SELECT set_config('default_transaction_read_only', 'off', false)";
        String objeto = "SELECT lo_from_bytea(0, 'chat')";
        try (Connection conexao = comoRole(); Statement comando = conexao.createStatement()) {
            comando.executeQuery(semLimite).close();
            comando.executeQuery("SELECT pg_sleep(2.2)").close();
            comando.executeQuery(semLeitura).close();
            assertThatCode(() -> comando.executeQuery(objeto).close()).doesNotThrowAnyException();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pg_largeobject_metadata", Integer.class)).isOne();
        }
        for (String sql : List.of(semLimite, semLeitura, objeto)) {
            assertThatThrownBy(() -> consulta.executar(sql + " FROM v_movimentos"))
                    .isInstanceOf(ConsultaRecusadaException.class).hasMessageContaining("função fora da lista");
        }
    }

    /** Por que o guard confere as colunas: sem parênteses, o nome que não é de coluna vira uma chamada de função. */
    @Test
    void oPostgresChamaFuncaoComCaraDeColuna() {
        assertThat(new JdbcTemplate(chat).queryForObject("SELECT m.row_to_json FROM v_movimentos m LIMIT 1", String.class))
                .contains("\"movimento_id\"");
        assertThatThrownBy(() -> consulta.executar("SELECT m.row_to_json FROM v_movimentos m"))
                .isInstanceOf(ConsultaRecusadaException.class).hasMessageContaining("coluna desconhecida");
    }

    // O resto da aplicação

    @Test
    void oDataSourcePrincipalContinuaODaAplicacao() {
        assertThat(new JdbcTemplate(principal).queryForObject("SELECT current_user", String.class))
                .isEqualTo(POSTGRES.getUsername());
        assertThat(jdbc.queryForObject("SELECT current_user", String.class)).isEqualTo(POSTGRES.getUsername());
        assertThat(new JdbcTemplate(chat).queryForObject("SELECT current_user", String.class))
                .isEqualTo("vortex_chat_ro");
    }

    /** Com um segundo DataSource à vista, o {@code db} do Boot viraria um grupo com os dois. */
    @Test
    void oHealthNaoOlhaOBancoDoChat() {
        assertThat(health.getContributor("db")).isInstanceOf(DataSourceHealthIndicator.class);
    }

    /** O DataSource do chat, criado como na subida. */
    private static HikariDataSource conectar(String url, String senha) {
        return new ChatDataSourceConfig().chatDataSource(new MockEnvironment()
                .withProperty("spring.datasource.url", url)
                .withProperty("vortex.chat.datasource.password", senha));
    }

    private static void subir(String url, String senha) {
        conectar(url, senha).close();
    }

    private static Connection comoRole() throws SQLException {
        return DriverManager.getConnection(URL, "vortex_chat_ro", SENHA);
    }

    private static AbstractThrowableAssert<?, ? extends Throwable> assertQueORoleNaoPode(Statement comando, String sql) {
        return assertThatThrownBy(() -> comando.execute(sql)).isInstanceOf(SQLException.class);
    }

    private static void administrar(String... comandos) {
        try (Connection conexao = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement comando = conexao.createStatement()) {
            for (String sql : comandos) {
                comando.execute(sql);
            }
        } catch (SQLException e) {
            throw new ExceptionInInitializerError(e);
        }
    }
}
