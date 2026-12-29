# Testes E2E - Sistema de Estoque Vortex

Este diretório contém todos os testes end-to-end (E2E) para a aplicação Sistema de Estoque Vortex, implementados usando Playwright.

## Estrutura dos Testes

### Arquivos de Teste

1. **`vue.spec.ts`** - Testes da página inicial (Home)
   - Verifica o carregamento da página principal
   - Testa o card de boas-vindas
   - Valida o teste de conexão com a API
   - Testa navegação através dos cards da home

2. **`navigation.spec.ts`** - Testes de navegação geral
   - Navegação via sidebar em todas as páginas
   - Funcionamento do toggle de tema
   - Comportamento do sidebar rail mode
   - Atualização correta dos títulos das páginas

3. **`product-types.spec.ts`** - Testes da página de Tipos de Produto
   - CRUD completo de tipos de produto
   - Validação de formulários
   - Funcionalidade de pesquisa
   - Abertura e fechamento de diálogos

4. **`products.spec.ts`** - Testes da página de Produtos
   - CRUD completo de produtos
   - Validação de formulários com campos obrigatórios
   - Exibição de valores monetários formatados
   - Indicadores visuais de estoque (chips coloridos)

5. **`movements.spec.ts`** - Testes da página de Movimentação
   - CRUD de movimentações de estoque
   - Filtros por tipo de movimentação (Entrada/Saída)
   - Validação de quantidades
   - Formatação de datas e valores

6. **`reports.spec.ts`** - Testes da página de Relatórios
   - Exibição de cards de estatísticas
   - Carregamento de gráficos
   - Formatação de valores monetários e percentuais
   - Responsividade dos gráficos

7. **`integration.spec.ts`** - Testes de integração
   - Fluxo completo de navegação
   - Funcionamento do tema em todas as páginas
   - Testes de responsividade
   - Verificação de carregamento de dados

8. **`accessibility.spec.ts`** - Testes de acessibilidade
   - Estrutura correta de cabeçalhos
   - Tempo de carregamento das páginas
   - Design responsivo em diferentes viewports

9. **`data-tables.spec.ts`** - Comportamento comum das tabelas de cadastro
   - Mesma verificação nas telas de Tipos de Produto, Produtos e Movimentação, num laço
   - O indicador de carregamento do `v-data-table` some quando os dados chegam

10. **`auth.spec.ts`** - Visita sem sessão
    - Uma página do app aberta sem sessão redireciona para o app de login

11. **`login-flow.spec.ts`** - Login de ponta a ponta, pela tela e sem a sessão gravada
    - Visita sem sessão, cadastro de uma conta nova e volta logada para a página pedida, com a URL limpa
    - Saída pelo menu do usuário, senha errada (mostra o erro e fica no login) e novo login com a mesma conta
    - Depois da saída, o refresh token daquela sessão responde 401 no serviço de autorização
    - Cadastro aberto direto no app de login termina no app principal

## Como Executar os Testes

### Pré-requisitos

1. Certifique-se de que o backend está rodando na porta 8080 e o serviço de autorização na 8081
   (por exemplo `./start-vortex.sh --modo leve -e dev -m none`, que também serve os dois
   frontends compilados nas portas 5173 e 3001)
2. Instale as dependências do frontend: `npm install`
3. Instale os browsers do Playwright: `npx playwright install`

### Autenticação

Todas as rotas exigem login. O projeto `setup` (`auth.setup.ts`) roda antes dos projetos de
browser: cadastra um usuário novo em `POST /api/auth/register`, faz login em `/api/auth/login` e
grava `playwright/.auth/user.json` (fora do git) com as chaves de localStorage que o app lê:
`accessToken`, `refreshToken` e `vortex_user`. O `auth.spec.ts` roda sem sessão e prova que a
visita é redirecionada para o app de login. URLs: `PLAYWRIGHT_AUTH_API_URL` (padrão
`http://localhost:8081`) e `PLAYWRIGHT_AUTH_APP_URL` (padrão `http://localhost:3001`).

A sessão gravada serve por uns 15 minutos, a validade do access token. Depois disso, o primeiro teste
que chama a API troca o refresh token do arquivo por outro, que só ele conhece. Mais de 10 segundos
depois, o teste seguinte apresenta o token já trocado: o serviço o trata como cópia e revoga a
sessão, e dali em diante quem chama a API cai no login ([ADR 0022](../../../docs/adr/0022-refresh-token-rotation-and-reuse-detection.md)).

- O `npx playwright test` roda o `setup` a cada execução e grava uma sessão nova. Para uma execução
  de mais de 15 minutos, suba o serviço de autorização com `JWT_ACCESS_TOKEN_EXPIRATION` maior.
- O `--ui` não roda o `setup` por padrão. Antes de abrir, e de novo a cada 15 minutos, grave a
  sessão com `npx playwright test --project=setup`.

O `login-flow.spec.ts` também roda sem sessão, mas passa pelos formulários do app de login. Condições
dele:

- **Destino do cadastro aberto direto**: é a `VITE_MAIN_APP_URL` com que o app de login foi compilado
  ou, sem ela, `http://localhost:5173`. O spec espera a 5173; com outro destino, passe o endereço em
  `PLAYWRIGHT_LOGIN_DEFAULT_APP_URL` (por exemplo `http://localhost:4173` com
  `./start-vortex.sh -e prd -r dev`). O app precisa estar no ar nesse endereço, mesmo que a
  `PLAYWRIGHT_BASE_URL` seja outra.
- **Origem aceita na volta**: compilado com `VITE_MAIN_APP_URL`, o app de login só devolve a sessão
  para ela, então a `PLAYWRIGHT_BASE_URL` tem de ser essa mesma origem. É o caso do login que o
  `start-vortex.sh` compila junto com o app.
- **Limite de senhas erradas**: o serviço de autorização recusa qualquer login do mesmo IP depois de
  5 falhas em 15 minutos, e um login certo não zera a conta. Cada navegador gasta uma por execução:
  uma no `npm run test:e2e` (só Chromium) e três no `npx playwright test` sem `--project`. Na
  execução que chega à 5ª falha, o próprio `login-flow` para no passo "entrar com a mesma conta volta
  ao app", com a página no login. Nas seguintes quem falha é o `setup`, com
  `Too many failed login attempts`, até as falhas saírem da janela.

### Comandos de Execução

```bash
# Executar todos os testes E2E
npm run test:e2e

# Executar testes em modo headless (padrão)
npx playwright test

# Executar testes com interface gráfica
npx playwright test --ui

# Executar um arquivo específico de testes
npx playwright test e2e/navigation.spec.ts

# Executar testes em um browser específico
npx playwright test --project=chromium

# Executar testes em modo debug
npx playwright test --debug

# Testar o container do docker compose (porta 3000), que precisa já estar de pé
# (o cadastro direto do login-flow termina na 5173, que também precisa responder)
PLAYWRIGHT_BASE_URL=http://localhost:3000 npm run test:e2e

# O mesmo, com o app de login compilado com VITE_MAIN_APP_URL=http://localhost:3000
PLAYWRIGHT_BASE_URL=http://localhost:3000 PLAYWRIGHT_LOGIN_DEFAULT_APP_URL=http://localhost:3000 npm run test:e2e
```

Com `PLAYWRIGHT_BASE_URL` definida, o Playwright testa essa URL como está e não sobe servidor
nenhum: se o container não responder, o projeto `setup` falha no primeiro `page.goto`. Sem a
variável, o alvo é `http://localhost:5173` e o Playwright reaproveita o que já responde na porta
(dev server ou o modo leve) ou sobe o dev server do Vite.

### Relatórios

Após a execução, os relatórios são gerados em:
- `playwright-report/` - Relatório HTML interativo
- `test-results/` - Screenshots e vídeos de falhas

Para visualizar o relatório:
```bash
npx playwright show-report
```

## No CI

O workflow `.github/workflows/e2e.yml` roda o `npm run test:e2e` em todo pull request, e em todo push na `master`,
que muda um dos dois frontends ou os backends deles. O job `e2e` compila tudo a partir do commit e sobe a pilha
inteira: PostgreSQL do serviço de autorização, os dois backends como jar e os dois frontends no nginx do modo leve
(5173 e 3001), com um par de chaves RSA que só existe naquela execução.

- **Só Chromium**: por causa do limite de senhas erradas (acima). Com duas novas tentativas, a execução gasta no
  máximo três; com Firefox e WebKit seriam até nove, acima do limite.
- **Teste instável reprova**: o que falha e passa numa nova tentativa deixa o check vermelho
  (`failOnFlakyTests`). Rodar de novo até ficar verde esconde o problema: corrija a espera do teste.
- **Relatório**: o artifact `playwright-report` sai com a suíte verde ou vermelha, com o trace da primeira nova
  tentativa. Baixe pela página da execução, ou com `gh run download <id> -n playwright-report -D relatorio`, e abra
  com `npx playwright show-report relatorio`.
- **Limite de tempo**: em 12 minutos o Playwright encerra a execução e grava o relatório do que rodou
  (`globalTimeout`). O passo do workflow tem 15 e precisa continuar maior: quando é ele que estoura, o Playwright
  não é avisado e o relatório não sai.
- **Logs dos serviços**: o artifact `e2e-service-logs` só sai quando o job falha. Nenhum teste de hoje pede
  redefinição de senha. Antes de criar um, cuide destes logs: no perfil `leve` o serviço de autorização registra o
  e-mail inteiro, com o link, e o nginx registra o caminho `/reset-password/<token>`.

Para repetir a configuração do CI na máquina, com a pilha já no ar:
`CI=1 PLAYWRIGHT_BASE_URL=http://localhost:5173 npm run test:e2e`.

## Configuração

A configuração dos testes está em `playwright.config.ts`:

- **Timeout**: 30 segundos por teste; em CI, 12 minutos para a execução inteira
- **Browsers**: Chromium, Firefox, WebKit
- **Base URL**: http://localhost:5173 (dev server; com `CI` definida, `vite preview` na mesma porta), ou a
  URL de `PLAYWRIGHT_BASE_URL`, já no ar, sem servidor subido pelo Playwright
- **Retry**: 2 tentativas em CI, e teste que só passa na nova tentativa reprova a execução
- **Traces**: Capturados em caso de falha

## Estrutura dos Testes

### Padrões Utilizados

1. **Page Object Model**: Não implementado explicitamente, mas cada teste foca em uma página específica
2. **Seletores Robustos**: Uso de seletores baseados em texto e roles quando possível
3. **Waits Explícitos**: Aguardar elementos específicos ao invés de timeouts fixos
4. **Isolamento**: Cada teste é independente e pode ser executado isoladamente

### Boas Práticas Implementadas

- ✅ Testes organizados por funcionalidade
- ✅ Uso de `beforeEach` para setup comum
- ✅ Verificação de elementos visíveis antes da interação
- ✅ Timeouts apropriados para carregamento de dados
- ✅ Testes de responsividade
- ✅ Validação de acessibilidade básica
- ✅ Testes de integração end-to-end

## Manutenção

### Atualizando Testes

Quando a interface da aplicação mudar:

1. **Seletores**: Atualize os seletores se elementos mudarem
2. **Textos**: Ajuste textos esperados se labels mudarem
3. **Fluxos**: Modifique fluxos de teste se a navegação mudar
4. **Timeouts**: Ajuste timeouts se a performance mudar

### Debugging

Para debuggar testes que falharam:

1. Use `--debug` para execução passo a passo
2. Verifique screenshots em `test-results/`
3. Use `--headed` para ver o browser durante execução
4. Adicione `await page.pause()` para pausar em pontos específicos

## Considerações Especiais

### Dependências Externas

- **Backend API**: Testes assumem que o backend está funcionando
- **Dados**: Alguns testes podem falhar se não houver dados no sistema
- **Rede**: Conexão com internet necessária para ícones e fonts

### Limitações Conhecidas

1. Testes não criam dados de teste isolados
2. Dependem do estado atual do banco de dados
3. Alguns testes podem ser flaky devido a timing de rede

### Performance

Os testes são otimizados para:
- Execução paralela (2 workers)
- Reutilização de contexto quando possível
- Seletores eficientes
- Timeouts apropriados 