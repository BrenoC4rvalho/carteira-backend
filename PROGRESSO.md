# Progresso da implementação

## Em andamento

- Spec 02, S02-T04: remoção de membro, alteração e arquivamento da carteira (AUTH-02/03).
- Última verificação: `./mvnw -q verify` passou com inclusão de membro, 403 para membro administrador e 404 para estranho.
- Próxima ação: escrever teste HTTP de remoção com JWT ainda válido, versão e leitura da carteira arquivada.

## Estado das specs

| Spec | Estado | Evidência ou próximo passo |
| --- | --- | --- |
| 01 | Concluída | ARQ-01–03; `./mvnw -q verify` passou; tag `spec-01` após o commit de fechamento |
| 02 | Em andamento | S02-T01 |
| 03 | Pendente | Metas e categorias |
| 04 | Pendente | Contas e transferências |
| 05 | Pendente | Movimentações e liquidações |
| 06 | Pendente | Recorrências, parcelas e alertas |
| 07 | Pendente | Cartões e faturas |
| 08 | Pendente | Visão mensal e cenário integrado |
| 09 | Pendente | Docker, CI e deploy |

## Tarefas por spec

| ID | Objetivo | Critérios | Depende de | Estado | Verificação |
| --- | --- | --- | --- | --- | --- |
| S01-T01 | Maven Wrapper, estrutura modular e CI inicial | ARQ-01 | — | Concluída | ArchitectureTest e build Maven |
| S01-T02 | PostgreSQL, Flyway, Testcontainers e lint | ARQ-02 | S01-T01 | Concluída | Migração com banco real e verify |
| S01-T03 | Restrições de carteira no esquema base | ARQ-02 | S01-T02 | Concluída | Teste de FKs cruzadas |
| S01-T04 | Erros, auditoria, versões e idempotência | ARQ-03 | S01-T03 | Concluída | Teste de concorrência e rollback |
| S01-T05 | Contrato OpenAPI e guia com gate de rotas | ARQ-01–03 | S01-T04 | Concluída | verify e validação de contrato |
| S02-T01 | Cadastro e CSRF | AUTH-01 (cadastro e CSRF) | S01-T05 | Concluída | HTTP com e sem CSRF, senha e duplicidade |
| S02-T02 | Login JWT e usuário atual | AUTH-01 (login e access) | S02-T01 | Concluída | HTTP com cookies, JWT e /me |
| S02-T02R | Refresh, rotação, reuso, logout e rate limit | AUTH-01 (refresh e revogação) | S02-T02 | Concluída | HTTP com refresh sem access, reuso, logout e 429 |
| S02-T03 | Criar, listar e ler carteiras | AUTH-02, AUTH-03 (isolamento) | S02-T02R | Concluída | HTTP de dono e estranho |
| S02-T03M | Incluir e listar membros | AUTH-02 | S02-T03 | Concluída | HTTP de dono, membro e estranho |
| S02-T04 | Revogação de membro e arquivamento | AUTH-02, AUTH-03 | S02-T03M | Em andamento | HTTP com JWT válido após remoção |

## Entregas verificadas

- S01-T01/ARQ-01: `ArchitectureTest` falhou inicialmente porque nenhum módulo existia; passou após a criação dos oito módulos declarados. `./mvnw -q -Dtest=ArchitectureTest test` passou. Maven Wrapper 3.9.12 e CI mínima criados.
- S01-T02/ARQ-02: `DatabaseMigrationIT` falhou inicialmente porque `audit_event` não existia; passou após Flyway V1. `./mvnw -q -Dit.test=DatabaseMigrationIT verify` passou, incluindo Checkstyle e ArchitectureTest, com PostgreSQL 17.12 via Testcontainers.
- S01-T03/ARQ-02: `WalletForeignKeysIT` falhou inicialmente porque `app_user` não existia; passou após Flyway V2. Banco rejeita referências cruzadas de conta, categoria e fatura. `./mvnw -q verify` passou com os testes atuais.
- S01-T04/ARQ-03: `IdempotencyIT` falhou inicialmente porque comandos concorrentes retornavam respostas diferentes; passou após Flyway V3 e serviço transacional. Repetição gera um efeito, carga diferente conflita e rollback libera chave e auditoria. `VersionGuardTest` cobre `If-Match`. `./mvnw -q verify` passou.
- S01-T05/ARQ-01–03: `ApiContractIT` falhou inicialmente porque o OpenAPI não existia; passou após criar OpenAPI 3.1 e guia. Teste compara rotas `/api/v1` com método/caminho do contrato. `./mvnw -q verify` passou, incluindo Checkstyle e PostgreSQL 17 via Testcontainers. Nenhuma rota de produto existe ainda.
- S02-T01/AUTH-01 parcial: `AuthRegistrationIT` falhou inicialmente com 401 em `/auth/csrf`; passou após CSRF SPA e cadastro. Testa 403 sem CSRF, e-mail normalizado, hash BCrypt, senha inválida e duplicidade. `ApiContractIT` cobre ambas as rotas documentadas. `./mvnw -q verify` passou.
- S02-T02/AUTH-01 parcial: `AuthLoginIT` falhou inicialmente com 403 em `/auth/login`; passou após criar sessão persistida, JWT RS256 de 15 minutos, cookies HttpOnly e leitura de `/auth/me`. Testa 401 anônimo e credenciais inválidas. `./mvnw -q verify` passou e OpenAPI cobre as novas rotas.
- S02-T02R/AUTH-01 parcial: `AuthRefreshIT` falhou inicialmente com 401 no refresh/logout e sem 429 no sexto login; passou após Flyway V5, rotação serializada, detecção de reuso com revogação confirmada e limitação persistente por conta/origem. Ajustado `/auth/csrf` para 204 sem corpo, com uso do cookie legível pelo frontend; `AuthRegistrationIT` e guia validam o contrato. `./mvnw -q verify` passou.
- S02-T03/AUTH-02/03 parcial: `WalletAccessIT` falhou inicialmente com 401 ao criar carteira; passou após Flyway V6 e as rotas de criação, listagem e leitura. O dono vem do JWT e um usuário sem vínculo recebe 404 no detalhe e não vê a carteira na lista. `./mvnw -q verify` passou com documentação das três operações.
- S02-T03M/AUTH-02 parcial: `WalletAccessIT` falhou inicialmente com 403 ao incluir membro; passou após operações de inclusão/listagem. Dono usa `If-Match`, membro ganha leitura, membro não inclui terceiros e estranho permanece 404. `./mvnw -q verify` passou com OpenAPI e guia atualizados.

## Decisões e bloqueios

- Pacote Java `br.com.carteira`; Spring Boot 4.0.10 e Spring Modulith 2.0.10.
- Maven Central só está acessível por comando escalado neste ambiente; o download de Modulith 2.0.10 foi comprovado.
- Critérios que dependem de funcionalidades de specs posteriores só serão fechados depois da evidência integrada correspondente.
- A validação de autorização na repetição é um argumento obrigatório do serviço de idempotência e roda antes de buscar a resposta salva. Os chamadores devem fornecer a checagem de acesso atual.
- S02-T01 foi reduzida a cadastro e CSRF para manter a fatia pequena; o login e a limitação de tentativas passaram para S02-T02, sem alterar dependências.
- S02-T02 foi reduzida a login JWT e `/auth/me`; refresh, logout e rate limit estão em S02-T02R, antes das carteiras.
- S02-T03 foi reduzida a criar/listar/ler carteiras; inclusão de membros está em S02-T03M e remoção/arquivamento em S02-T04.
- A chave RSA é gerada na inicialização no perfil atual; a leitura obrigatória de segredo persistente no perfil de produção será implementada na Spec 09. Reiniciar a aplicação invalida access tokens atuais nesta fase.
