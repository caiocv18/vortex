package br.com.vortex.application.chat;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.SQLExceptionOverride;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.jdbc.health.DataSourceHealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.sql.SQLException;

/**
 * A conexão do chat do estoque, com o role {@code vortex_chat_ro} no mesmo banco da aplicação (ADR 0021). Só existe com
 * {@code vortex.chat.enabled=true} e o perfil {@code postgres}: as views são da V7, e o H2 e o Oracle não as têm.
 *
 * <p>O {@code defaultCandidate = false} deixa este DataSource fora de toda injeção que não o peça pelo nome. O JPA, o
 * Flyway e o {@code JdbcTemplate} continuam no principal, e a autoconfiguração dele não recua.
 *
 * <p>O role é criado à mão e a URL é a da aplicação, então a conexão não confia em nenhum dos dois: ela mesma põe os
 * limites, e a subida pergunta ao banco quem conectou.
 */
@Configuration(proxyBeanMethods = false)
@Profile("postgres")
@ConditionalOnProperty(name = "vortex.chat.enabled", havingValue = "true")
public class ChatDataSourceConfig {

    static final String DATA_SOURCE = "chatDataSource";
    /** O nome é fixo: é a ele que o afterMigrate concede a leitura das views. */
    static final String ROLE = "vortex_chat_ro";
    private static final int CONEXOES = 2;
    /** O LIMIT do guard conta linhas, não bytes. Cem linhas com todas as colunas das três views não passam da metade disto. */
    private static final String BYTES_NO_MAXIMO = "1M";
    /**
     * Os mesmos limites que o administrador põe no role. O {@code setReadOnly} do pool não serve no lugar do primeiro: com
     * autocommit, que é como o chat consulta, o driver não manda nada ao banco.
     */
    private static final String LIMITES = "SET default_transaction_read_only = on; SET statement_timeout = '2s'";

    /**
     * Conecta já na subida: um role que não existe ou uma senha errada param o boot, não a primeira pergunta. A senha vem
     * do {@code Environment}, que recusa a variável ausente e a cita no erro; um {@code @Value} pode entregar o texto
     * {@code ${VORTEX_CHAT_DB_PASSWORD}} como se fosse a senha.
     */
    @Bean(name = DATA_SOURCE, defaultCandidate = false)
    HikariDataSource chatDataSource(Environment environment) {
        String senha = environment.getRequiredProperty("vortex.chat.datasource.password");
        if (senha.isBlank()) {
            throw new IllegalStateException("VORTEX_CHAT_DB_PASSWORD está vazia: o chat não sobe sem a senha de " + ROLE);
        }
        String url = environment.getRequiredProperty("spring.datasource.url");
        HikariConfig config = new HikariConfig();
        config.setPoolName("vortex-chat");
        // No fim da URL, e não numa propriedade do pool: para o driver a URL ganha da propriedade, e nela vale o último
        config.setJdbcUrl(url + (url.contains("?") ? "&" : "?") + "maxResultBuffer=" + BYTES_NO_MAXIMO);
        config.setUsername(ROLE);
        config.setPassword(senha);
        config.setConnectionInitSql(LIMITES);
        config.setExceptionOverride(new DescartaNoErro());
        config.setMaximumPoolSize(CONEXOES);
        config.setMinimumIdle(0);
        HikariDataSource dataSource = new HikariDataSource(config);
        conferirQuemConectou(dataSource);
        return dataSource;
    }

    /** Um {@code user} na URL também ganha do que o pool pede, e o chat leria toda tabela, como dono delas. */
    private static void conferirQuemConectou(HikariDataSource dataSource) {
        String usuario = new JdbcTemplate(dataSource).queryForObject("SELECT current_user", String.class);
        if (!ROLE.equals(usuario)) {
            dataSource.close();
            throw new IllegalStateException("o chat conectou como " + usuario + ", e não como " + ROLE
                    + ": tire o usuário e a senha da URL do banco (VORTEX_DB_URL)");
        }
    }

    /**
     * Uma conexão que devolveu erro sai do pool. O driver só recomeça a conta de bytes depois de uma consulta que deu
     * certo: de uma cortada no meio, quem pagaria é a pergunta seguinte, talvez de outra pessoa.
     */
    private static final class DescartaNoErro implements SQLExceptionOverride {

        // O enum Override da interface encobre a anotação de mesmo nome
        @java.lang.Override
        public Override adjudicate(SQLException erro) {
            return Override.MUST_EVICT;
        }
    }

    @Bean
    ConsultaSomenteLeitura consultaSomenteLeitura(@Qualifier(DATA_SOURCE) DataSource dataSource) {
        return new ConsultaSomenteLeitura(dataSource);
    }

    /**
     * O {@code db} do health com o DataSource principal só, como era. O do Boot junta todo DataSource do contexto, até o
     * que tem {@code defaultCandidate = false}, e um problema no chat tiraria a aplicação do ar. Ele recua diante deste
     * nome de bean.
     */
    @Bean
    DataSourceHealthIndicator dbHealthContributor(DataSource dataSource) {
        return new DataSourceHealthIndicator(dataSource);
    }
}
