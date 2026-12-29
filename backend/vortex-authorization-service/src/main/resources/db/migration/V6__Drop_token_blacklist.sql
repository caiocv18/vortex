-- A tabela nasceu na V1 para guardar tokens invalidados antes da hora, mas nenhum código a leu nem gravou.
-- O logout revoga a linha de auth.refresh_tokens, e o access token já emitido vale até expirar.
-- O índice idx_token_blacklist_token sai junto com a tabela.
DROP TABLE auth.token_blacklist;
