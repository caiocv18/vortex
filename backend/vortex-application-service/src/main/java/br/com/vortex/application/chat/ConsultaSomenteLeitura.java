package br.com.vortex.application.chat;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;

/** O caminho de uma consulta do chat até o banco: passa pelo {@link SqlGuard} e roda como {@code vortex_chat_ro}. */
public class ConsultaSomenteLeitura {

    private final SqlGuard guard = new SqlGuard();
    private final JdbcTemplate jdbc;

    ConsultaSomenteLeitura(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    /**
     * Roda a consulta e devolve no máximo 100 linhas.
     *
     * @param sql um SELECT sobre as views do chat
     * @return uma linha por mapa, com as colunas na ordem do SELECT
     * @throws ConsultaRecusadaException se o guard recusar a consulta, que então não chega ao banco
     * @throws DataAccessException       se ela passar de dois segundos no banco ou a resposta passar de 1 MB
     */
    public List<Map<String, Object>> executar(String sql) {
        return jdbc.queryForList(guard.validar(sql));
    }
}
