-- Roda no fim de todo migrate, então em toda subida, e não entra no histórico do Flyway. Repetir um GRANT não muda nada.
-- Fica aqui, e não na V7, porque o role é criado fora do Flyway (ADR 0021): criado depois da migração, ele ganha a leitura
-- na subida seguinte. Sem o role, não faz nada.
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'vortex_chat_ro') THEN
        GRANT SELECT ON v_saldo_produto, v_movimentos, v_lucro_produto TO vortex_chat_ro;
    END IF;
END
$$;
