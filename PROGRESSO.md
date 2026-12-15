# Progresso da implementação

## Cancelamento de recorrências — validação backend
- Reaproveitado o `PATCH .../occurrences/{index}` existente para cancelamento individual e a partir de um índice em séries de caixa e cartão. A API já valida carteira, permissão de membro, cartão, ETag e bloqueia `THIS_AND_FUTURE` para ocorrência de mês passado; o cancelamento cria exceção/revisão sem estornar liquidações ou compras.
- Resposta da série de cartão agora inclui `protectedPurchaseIds` (vazio por padrão; no cancelamento futuro lista compras ativas confirmadas preservadas). Caixa já retornava `protectedOccurrenceIds` para registros liquidados preservados. OpenAPI atualizado.
- `./mvnw -q -Dtest=br.com.carteira.CardsIT,br.com.carteira.TransactionsIT test` passou; o teste de cancelamento futuro de cartão confirma status CONFIRMED preservado e ID em `protectedPurchaseIds`. `./mvnw -q -Dtest=br.com.carteira.ApiContractIT test` passou.
- API local reconstruída com `docker compose up -d --build`, porém readiness via `127.0.0.1:8080` falha com curl 7; novas chamadas Docker retornam `permission denied` no socket, impedindo validar o serviço publicado no runner.

## Em andamento

- Modalidades e reajustes de cartão: Única, Parcelada e Recorrente passam a ser exclusivas; criação e edição rejeitam `installments > 1` com recorrência por `422 INVALID_CARD_MODALITY`, sem gravação. A regra substitui a combinação da Spec 12 para novos dados; séries e grupos legados seguem consultáveis e confirmáveis, com parcelas, vencimentos e limite preservados.
- O `PATCH .../purchase-series/{seriesId}/price-change` agenda o aumento por índice ou data, preserva exceções e compras confirmadas e retorna valores, diferença e primeira ocorrência elegível. A V48 adiciona histórico e avisos de cartão com chaves de isolamento por carteira e cartão; `GET /alerts` identifica a origem com `cardId`. O processamento diário observa o mesmo período de exibição de caixa, evita duplicidade e retira avisos substituídos ou cancelados.
- TDD HTTP reproduziu a combinação indevida e a ausência do reajuste. `CardsIT`, `DatabaseMigrationIT`, `AlertsIT`, `DailyProcessingIT` e `ApiContractIT` passaram com Docker, incluindo modalidades, séries legadas, agendamento de 100,00 para 120,00, ocorrências anteriores, carteira alheia, processamento diário, concorrência, limites e migração V47–V48. O OpenAPI e o guia descrevem os contratos e erros.
- Validação final: `./mvnw -q verify` com Docker retornou código 0; Failsafe: 144 testes em 18 classes, zero falhas, erros ou ignorados; Surefire: 10 testes em 8 classes, zero falhas, erros ou ignorados. A primeira tentativa no sandbox falhou por ausência de acesso ao Docker; a repetição autorizada passou. API local atualizada com `docker compose up -d --build --no-deps --wait api`, preservando o volume PostgreSQL; migração V48 aplicada e serviço saudável.

- Correção do contrato `GET /api/v1/wallets/{walletId}/cards/{cardId}/invoices/{closingMonth}/recurring-occurrences`: testes HTTP reproduziram campos de origem ausentes em previsões e compras confirmadas. A resposta expõe descrição e data efetivas e total do grupo, preservando valor da parcela, revisão/exceção, isolamento e realocação distante. `./mvnw -q -Dit.test=CardsIT,ApiContractIT verify`, testes dirigidos e `./mvnw -q verify` passaram com Docker; Failsafe registrou 138 integrações, zero falhas, erros ou ignorados. `ApiContractIT` passou novamente após o ajuste final do OpenAPI. A API local foi atualizada com `docker compose up -d --build --no-deps --wait api`; PostgreSQL e volume `backend_postgres_data` mantiveram a identidade. Teste HTTP com carteira isolada realocou parcela para 2029-03 e recebeu `occurrenceDescription: "Curso de teste"`, `occurrenceDate: "2027-01-10"`, `occurrenceTotalAmount: "300.00"` e `amount: "100.00"`.

- Fechamento Spec 12: `./mvnw verify` retornou código 0 com Docker; Failsafe registrou 137 testes, zero falhas, erros ou ignorados; Surefire executou 9 testes e Checkstyle registrou zero violações. `IntegratedScenarioIT` passou. `docker build -t carteira-api:local .` e `bash docker/smoke.sh` retornaram código 0; o smoke validou fluxo HTTP, persistência e restauração isolada. A spec local não rastreada foi preservada.

- Revisão S12-T02: a confirmação mensal de compra parcelada retornava apenas o valor da primeira parcela. Teste HTTP reproduziu 100,01 em vez de 300,01; o total e o item agora retornam o valor integral da ocorrência. Testes dirigidos e contrato passaram com Docker.

- Revisão S12-T02/T04: teste HTTP reproduziu previsão ausente ao realocar ocorrência para fatura anterior à data da compra; a consulta de fatura e o orçamento agora resolvem a exceção. Testes também comprovaram caixa efetivo negativo/positivo, cancelamento, limite não bloqueante e reconciliação com o detalhamento. Migração da versão 44 preservou compra e grupo existentes. Testes dirigidos e `ApiContractIT` passaram com Docker.

- Revisão S12-T01: UUID de categoria malformado nas edições de compra e de séries era convertido em erro incorreto; testes HTTP reproduziram a falha e passaram com `400 INVALID_REQUEST`, sem gravar alterações, juntamente com `ApiContractIT`.

- S12-T04: testes HTTP reproduziram a ausência do comprometimento e passaram após implementar despesas por competência, previsões, aporte líquido, metas mínimas/máximas e alertas. Cobertos os dois cenários da spec, pagamentos parciais, parcelas, confirmação, despesa sem meta, histórico de tipo, retirada e estorno. V47 captura os tipos no lançamento e marca transferências antigas como estimadas; o tipo disponível na migração é a aproximação adotada para histórico irrecuperável. `./mvnw -q -Dit.test=MonthlyOverviewIT,CardsIT,DatabaseMigrationIT,ApiContractIT verify` e os testes dirigidos posteriores passaram com Docker.

- S12-T03: V46 cria orçamento por carteira e mês com modo, percentuais, versão e autor. Testes HTTP cobrem sugestão sem gravação, personalizado, receitas dinâmicas, repetição independente, ausência do mês anterior, zero, rateio em centavos, alterações do padrão, acesso e concorrência. `./mvnw -q -Dit.test=MonthlyOverviewIT,BudgetTargetsIT,DatabaseMigrationIT,ApiContractIT verify` passou com Docker: 17 testes sem falhas; teste adicional de concorrência e permissão também passou.

- S12-T02: V45 preserva séries antigas com uma parcela e permite vínculo série/índice/parcela. Testes HTTP reproduziram ausência de parcelas; após a correção validaram divisão de 300,01 em centavos, sobreposição entre faturas e anos, confirmação e replay, recarga, edição sem compra e rollback em fatura paga. `./mvnw -q -Dit.test=CardsIT,DatabaseMigrationIT,MonthlyOverviewIT,ApiContractIT verify` passou com Docker: 44 testes sem falhas; testes dirigidos posteriores também passaram.

- S12-T01: testes HTTP reproduziram rejeição de `categoryId: null` e preservação incorreta; limpeza individual e futura, preservação por omissão e categoria de outra carteira passaram. `./mvnw -q -Dit.test=TransactionsIT,CardsIT,ApiContractIT verify` passou com Docker: 73 testes sem falhas; após ampliar o teste de isolamento e atualizar o contrato, os testes dirigidos e `ApiContractIT` passaram.

- Spec 12 concluída: S12-T01–T04, migrações V45–V47, contrato, testes HTTP, verify completo e smoke Compose validados.

- Spec 11 concluída: S11-T01–T03, migrações, contrato, verify completo e smoke Compose validados.
- S11-T01: verificar referências e categorias pai antes da remoção; validar banco vazio e atualização da versão 41, histórico financeiro e links antigos.
- Histórico S11-T01, etapa parcial anterior ao commit: testes de `DatabaseMigrationIT` reproduziram a ausência da remoção e da verificação; V42 não destrutiva verifica os seis grupos de vínculos e mapeia categoria ausente para o pai confiável. `./mvnw -q -Dit.test=DatabaseMigrationIT#preflightMapsMissingCardCategoryToSameWalletParent+migrationRejectsIncompatibleSubcategoryBeforeDroppingData verify` passou com Docker. Nessa etapa, a remoção física e o teste completo de migração ainda estavam pendentes.
- Histórico S11-T01, etapa parcial: snapshots novos passaram a conter somente categorias; importação ignora subcategorias legadas e remove esse campo de replays antigos, sem alterar efeitos ou hash. Testes HTTP reproduziram os comportamentos antigos e `./mvnw -q -Dit.test=CategoryIT,ApiContractIT verify` passou com Docker. A remoção das rotas e demais campos foi concluída na etapa seguinte.
- S11-T01 concluída: V42 valida e mapeia vínculos e V43 repete a verificação sob bloqueio antes de remover colunas e tabela. Base vazia e atualização da versão 41 foram testadas com caixa, séries, cartão, fatura, saldos, auditoria e links; vínculo incompatível e escrita entre migrações abortam sem remover a tabela. Rotas e campos operacionais removidos; replays legados normalizados. `./mvnw -q -Dit.test=DatabaseMigrationIT,CategoryIT,ApiContractIT,CardsIT,TransactionsIT,IdempotencyIT verify` passou com Docker: 75 testes, zero falhas ou erros.
- S11-T02 concluída: projeções e detalhes de caixa e cartão retornam classificação, conta ou cartão e periodicidade efetivas desde a primeira ocorrência, inclusive séries sem término após os antigos limites. Os testes HTTP reproduziram campos ausentes e limites artificiais antes da correção e verificam ausência de baixa e cobrança. `./mvnw -q -Dit.test=TransactionsIT,CardsIT,MonthlyOverviewIT,ApiContractIT verify` passou com Docker: 69 testes, zero falhas ou erros.
- S11-T03 validada: testes HTTP reproduziram falhas de escopo, data excepcional e conta; com Clock controlado cobrem janeiro, 7 de fevereiro, março, virada de mês no fuso America/Sao_Paulo, revisão por índice, exceções e preservação do calendário. V44 preserva a conta prevista nas revisões; o cartão usa a vigência revisada. `./mvnw -q -Dit.test=TransactionsIT,CardsIT,MonthlyOverviewIT,DatabaseMigrationIT,ApiContractIT verify` passou com Docker: 83 testes, zero falhas, erros ou ignorados.
- Fechamento Spec 11: `./mvnw verify` com Docker retornou código 0; Failsafe registrou 121 testes, zero falhas, erros ou ignorados; Surefire, contrato, Checkstyle e `IntegratedScenarioIT` passaram. `docker build -t carteira-api:local .` e `bash docker/smoke.sh` retornaram código 0; o smoke confirmou fluxo HTTP, persistência do volume e restauração isolada. O arquivo local da Spec 11 permaneceu não rastreado e preservado.
- Contrato de séries recorrentes de caixa: GET retorna `intervalUnit` e `intervalCount` por ocorrência usando a regra resolvida no índice, inclusive projeções, ocorrências materializadas e exceções individuais; parcelas não recebem esses campos. Ocorrências materializadas ainda visíveis sob cancelamento mantêm a última periodicidade definida.
- Teste HTTP com `Clock` controlado reproduziu a ausência dos campos e passou após a correção, cobrindo mensal, bimestral, anual, revisão futura, exceção de data, alteração de valor e cancelamento. `./mvnw -q -Dit.test=TransactionsIT,ApiContractIT verify` e `./mvnw -q verify` passaram com Docker; Failsafe registrou 103 testes, sem falhas ou erros. Após acrescentar o exemplo OpenAPI, `./mvnw -q -Dit.test=ApiContractIT verify` passou.
- API local atualizada com `docker compose up -d --build --no-deps --wait api`, preservando PostgreSQL e volume. Teste HTTP isolado confirmou índices 1–5 com `MONTH/2` antes da revisão e `MONTH/2`, `MONTH/2`, `MONTH/1`, `MONTH/1`, `MONTH/1` depois; edição de valor a partir do índice 4 preservou datas mensais.
- Correção de contrato do estorno: o `ObjectMapper` próprio do controller serializava `LocalDate` como array. A resposta de estorno agora usa datas ISO, preservando o payload canônico de idempotência; replays antigos com `plannedDate` em array são normalizados na saída.
- Teste HTTP com `Clock` controlado reproduziu a falha pelo tipo JSON e passou após a correção, incluindo replay novo, replay legado e um único estorno no banco. `./mvnw -q -Dit.test=TransactionsIT,ApiContractIT verify` e `./mvnw -q verify` passaram com Docker; Failsafe registrou 101 testes, sem falhas ou erros.
- API local `backend-api-1` atualizada com `docker compose up -d --build --no-deps --wait api`, preservando o PostgreSQL. Teste HTTP isolado recebeu `201` com `plannedDate: "2026-12-12"` na resposta e no replay; consulta SQL confirmou um estorno. A tentativa de acesso HTTP no sandbox não alcançou a porta local e passou com acesso à rede do host.
- Spec 10 concluída: S10-T00–T08, incluindo as decisões de produto confirmadas. A reabertura após `bd0e4a6` foi resolvida com relógio controlado nos testes financeiros; a tag provisória anterior havia sido removida.
- Verificação final: `./mvnw -q verify` passou com código 0, Docker e PostgreSQL 17.12; Failsafe registrou 101 testes, zero falhas, erros ou testes ignorados. A tentativa anterior sem acesso ao Docker falhou na inicialização do Testcontainers.
- `docker build -t carteira-api:local .` e `bash docker/smoke.sh` passaram na revisão final; o smoke validou API, persistência do volume e restauração isolada. `IntegratedScenarioIT` passou no verify.
- Revisões futuras de séries de cartão preservam ocorrências confirmadas com seus dados próprios; `./mvnw -q -Dit.test=CardsIT,ApiContractIT verify` passou com Docker.
- `DatabaseMigrationIT` migrou um banco na versão 30 com usuário, conta e cartão antigos até a versão atual, verificando nome e metadados nulos e tipo de conta padrão; teste direcionado passou com Docker.
- S10-T07: confirmação mensal passou a retornar estado por item e valores decimais em texto; consulta mensal e OpenAPI também descrevem valores em texto. Teste vermelho por estado ausente seguido de `./mvnw -q -Dit.test=TransactionsIT,CardsIT,ApiContractIT verify` verde com Docker.
- S10-T07: recorrência de caixa parcialmente baixada continua elegível e a confirmação liquida somente o saldo restante. Teste reproduziu estado incorreto antes da correção; `TransactionsIT`, `CardsIT` e `ApiContractIT` passaram com Docker após a correção.
- S10-T08: `BankAccountsIT`, `TransactionsIT`, `CardsIT` e `MonthlyOverviewIT` compartilham `Clock` controlado com a aplicação e usam o fuso da carteira; os testes avançam o relógio para os limites exatos de 72 horas, vencimento e mudança de mês. A validação JWT usa o mesmo relógio, com expiração e novo login exercitados por HTTP. Os testes afetados e `AuthLoginIT`, `AuthRefreshIT` e `ApiContractIT` passaram com Docker.
- Próxima ação: integrar o frontend usando o OpenAPI e o guia; commits e tags permanecem locais.

## Estado das specs

| Spec | Estado | Evidência ou próximo passo |
| --- | --- | --- |
| 01 | Concluída | ARQ-01–03; `./mvnw -q verify` passou; tag `spec-01` após o commit de fechamento |
| 02 | Concluída | AUTH-01/02/03, incluindo matriz de quatro restrições em B; tag `spec-02` após checkpoint |
| 03 | Concluída | BUD-01/02/03, incluindo vínculo de subcategoria com categoria; tag `spec-03` após checkpoint |
| 04 | Concluída | ACC-01/02/03; `./mvnw -q verify` após baixa com conta sugerida arquivada; tag `spec-04` após commit S05-T02A |
| 05 | Concluída | TX-01/02/03/04; `./mvnw -q verify` passou; tag `spec-05` após commit de fechamento |
| 06 | Concluída | SER-01/02/03/04; `./mvnw -q verify` passou; tag `spec-06` após commit de fechamento |
| 07 | Concluída | CARD-01–04; `./mvnw -q verify` passou; tag `spec-07` após commit de fechamento |
| 08 | Concluída | VIEW-01/02, cenário integrado e recorrências de caixa; `./mvnw -q verify` passou; tag `spec-08` após o commit de fechamento |
| 09 | Concluída | OPS-01–03; full verify, build, Compose smoke, produção Secure/loopback/segredos; tag `spec-09` após commit de fechamento |
| 10 | Concluída | S10-T00–T08; relógio controlado, verify, contrato, migração e smoke validados |
| 11 | Concluída | S11-T01–T03; migrações, recorrências, escopos, verify e smoke Compose validados |
| 12 | Concluída | S12-T01–T04; migrações, contratos, verify e smoke Compose validados |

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
| S02-T04 | Revogação de membro e arquivamento | AUTH-02, AUTH-03 | S02-T03M | Concluída | HTTP com JWT válido após remoção, arquivo e versão |
| S03-T01 | Metas fixas e distribuição atômica versionada | BUD-01 | S02-T04 | Concluída | Testcontainer: padrão, isolamento, validação e concorrência |
| S03-T02A | Criar e listar categorias normalizadas | BUD-03 (categoria e permissão) | S03-T01 | Concluída | HTTP com dono, membro, duplicata e normalização |
| S03-T02B | Renomear e arquivar categorias | BUD-03 (histórico) | S03-T02A | Concluída | HTTP com If-Match e vínculo preservado |
| S03-T02C1 | Criar e listar subcategorias | BUD-03 (subcategoria e FK) | S03-T02B | Concluída | HTTP, normalização e FK composta da categoria |
| S03-T02C2 | Renomear e arquivar subcategorias | BUD-03 (histórico) | S03-T02C1 | Concluída | HTTP com If-Match e histórico preservado |
| S03-T03A | Criar e revogar links de exportação | BUD-02/03 (snapshot/token) | S03-T02C2 | Concluída | HTTP, token aleatório e hash, validade e revogação |
| S03-T03B | Importar snapshot com IDs próprios | BUD-02/03 (importação) | S03-T03A | Concluída | HTTP, atomicidade, repetição e estado de origem |
| S04-T01A | Abrir e listar contas com saldo inicial no diário | ACC-01 (abertura) | S03-T03B | Concluída | HTTP e soma SQL até hoje |
| S04-T01B | Ler conta e extrato com filtros | ACC-01 (leitura) | S04-T01A | Concluída | HTTP e totais independentes dos filtros |
| S04-T01C1 | Renomear conta versionada | ACC-03 (dados fixos) | S04-T01B | Concluída | HTTP com If-Match e imutabilidade da abertura |
| S04-T01C2 | Arquivar e reativar conta | ACC-03 (arquivo) | S04-T01C1 | Concluída | HTTP com saldo zero, membro e história |
| S04-T01D | Idempotência em abertura e importação | ARQ-03 (comandos POST) | S04-T01C2 | Concluída | HTTP com repetição e chave de carga diferente |
| S04-T02A | Transferir entre contas da carteira | ACC-01/02 (par atômico) | S04-T01D | Concluída | HTTP com idempotência, rollback e concorrência |
| S04-T02B | Listar e reverter transferências | ACC-02 (reversão) | S04-T02A | Concluída | HTTP com duas pernas compensatórias |
| S04-T02C | Concorrência e rollback de transferência | ACC-02 (concorrência/falha) | S04-T02B | Concluída | HTTP simultâneo e gatilho de falha no segundo lançamento |
| S05-T01A | Criar e listar movimentações pendentes | TX-01 (modelo/validação) | S04-T02C | Concluída | HTTP: meta, categoria, subcategoria, carteira e filtros |
| S05-T01B | Liquidação inicial no cadastro | TX-01 (atomicidade) | S05-T01A | Concluída | HTTP com rollback de conta/data inválida |
| S05-T02A | Baixa parcial/total e leitura individual | TX-02 (estados/atraso) | S05-T01B | Concluída | HTTP, diário e Clock |
| S05-T02B | Estorno de baixa | TX-04 (estorno) | S05-T02A | Concluída | HTTP, compensação única e histórico |
| S05-T03A | Editar ocorrência e classificação | TX-04 (edição) | S05-T02B | Concluída | HTTP versionado em pendente/quitado |
| S05-T03B1 | Cancelar ocorrência e compensar baixas | TX-04 (cancelamento) | S05-T03A | Concluída | HTTP, compensação e rollback |
| S05-T03B2 | Corrigir valor e baixa ativa | TX-04 (correção) | S05-T03B1 | Concluída | HTTP com reversão/substituição atômicas |
| S05-T04A | Lote explícito por IDs | TX-03 (lote) | S05-T03B2 | Concluída | HTTP, locks ordenados e idempotência |
| S05-T04B | Lote por mês/tipo | TX-03 (mês) | S05-T04A | Concluída | HTTP, mês vazio e parcial |
| S05-T04C | Concorrência e reenvio de lotes | TX-03/04 | S05-T04B | Concluída | HTTP paralelo, uma baixa e sem estouro de saldo |
| S05-T04D | Aceites cruzados AUTH-02/BUD-03 | AUTH-02/BUD-03 | S05-T04C | Concluída | HTTP multiusuário, FK lógica de subcategoria |
| S05-T04E | Integrar lote mensal à materialização de séries | TX-03/SER-03 | S06-T03A | Concluída | Lote encontra projeção e evita efeito antecipado |
| S05-T04F | Fechar aceites de lotes e overpayment | TX-03/04 | S06-T03B | Concluída | Receita mensal e concorrência de pagamento |
| S06-T01A | Calendário ancorado e centavos | SER-01 | S05-T04D | Concluída | Teste unitário de parcelas e datas |
| S06-T01B | Esquema e unicidade de ocorrência | SER-03 | S06-T01A | Concluída | Flyway, FK e índice por série/índice |
| S06-T02A | Criar e ler parcelamento finito | SER-01 | S06-T01B | Concluída | API, parcelas materializadas e idempotência |
| S06-T02B | Criar e ler recorrência projetada | SER-01 | S06-T02A | Concluída | API, vigência e sem efeito bancário |
| S06-T03A | Materialização ao liquidar mês | SER-03/TX-03 | S06-T02B | Concluída | Projeção encontrada sem caixa antecipado |
| S06-T03B | Concorrência e leitura por intervalo | SER-03 | S06-T03A | Concluída | Uma linha por índice, projeção arbitrária |
| S06-T04A | Editar/cancelar ocorrência individual | SER-02 | S06-T03B | Concluída | Exceção por índice, projeção e versão |
| S06-T04B1 | Editar agenda recorrente em diante | SER-02 | S06-T04A | Concluída | Âncora, intervalo e índices anteriores |
| S06-T04B2 | Cancelar revisões e preservar exceções | SER-02 | S06-T04B1 | Concluída | Cancelamento e exceções posteriores |
| S06-T04B3 | Proteger ocorrências passadas/liquidadas | SER-02 | S06-T04B2 | Concluída | IDs protegidos e edição futura segura |
| S06-T04C1 | Cancelar parcela individual | SER-02 | S06-T04B3 | Concluída | Índice preservado, previsão removida |
| S06-T04C2 | Repartir total futuro elegível | SER-02 | S06-T04C1 | Concluída | Centavos e total contratado histórico |
| S06-T04C3 | Proteger parcelas liquidadas | SER-02 | S06-T04C2 | Concluída | Saldo e diário preservados |
| S06-T05A | Aumento programado por índice | SER-04 | S06-T04C3 | Concluída | Valor anterior/novo/diferença e data |
| S06-T05B | Aumento programado por data | SER-04 | S06-T05A | Concluída | Primeira ocorrência elegível e exceções |
| S06-T05C | Gerar/listar alertas ativos | SER-04 | S06-T05B | Concluída | Janela de próximo mês e permissão |
| S06-T05D | Reavaliar revisão e disponibilidade | SER-04 | S06-T05C | Concluída | Cancelamento/substituição e histórico |
| S06-T06 | Processamento diário idempotente | SER-03/04 | S06-T05D | Concluída | Retomada por carteira e blocos limitados |
| S07-T01A | Calendário de fechamento e vencimento | CARD-01 | S06-T06 | Concluída | Teste puro de fronteiras, fevereiro e vencimento |
| S07-T01B | Criar/listar/ler cartão | CARD-04 | S07-T01A | Concluída | HTTP, permissão, limite e ciclo aberto |
| S07-T01C1 | Alterar nome/limite imediatamente | CARD-02 | S07-T01B | Concluída | If-Match e disponível recalculado |
| S07-T01C2 | Alterar ciclo com prévia de vigência | CARD-01 | S07-T01C1 | Concluída | Teste específico vermelho por rota ausente, verde; `./mvnw -q verify` passou |
| S07-T02A | Compra avulsa confirmada e ciclo | CARD-01 | S07-T01C2 | Concluída | Três datas em torno do fechamento; limite acima do máximo; `./mvnw -q verify` passou |
| S07-T02B | Parcelar compra em faturas consecutivas | CARD-02 | S07-T02A | Concluída | Três faturas e centavos, limite total; `./mvnw -q verify` passou |
| S07-T02C | Listar/detalhar faturas e limite | CARD-02/04 | S07-T02B | Concluída | Lista agregada, detalhe de compra, atraso; `./mvnw -q verify` passou |
| S07-T03A | Pagar fatura parcial/integral | CARD-02 | S07-T02C | Concluída | Pagamento parcial: caixa -40, saldo 60, limite usado 260; `./mvnw -q verify` passou |
| S07-T03B | Estornar pagamento de fatura | CARD-02 | S07-T03A | Concluída | Caixa, fatura e limite repostos com histórico; `./mvnw -q verify` passou |
| S07-T04A | Mover compra entre faturas | CARD-03 | S07-T03B | Concluída | Ida e volta, história, datas e limite; `./mvnw -q verify` passou |
| S07-T04B | Editar/cancelar compra confirmada | CARD-03 | S07-T04A | Concluída | Versão, conflito com pagamento ativo, liberação após estorno; `./mvnw -q verify` passou |
| S07-T05A | Criar e consultar série recorrente de cartão | CARD-04 | S07-T04B | Concluída | Três previsões e limite/caixa intactos; `./mvnw -q verify` passou |
| S07-T05B | Confirmar ocorrência de compra recorrente | CARD-04 | S07-T05A | Concluída | Duas rotas, confirmação única por índice e limite; `./mvnw -q verify` passou |
| S07-T05C1 | Editar/cancelar ocorrência individual | CARD-04 | S07-T05B | Concluída | Exceção, cancelamento, versão e proteção de confirmadas; `./mvnw -q verify` passou |
| S07-T05C2 | Editar/cancelar esta e futuras ocorrências | CARD-04 | S07-T05C1 | Concluída | Revisão futura, exceções e proteção de confirmadas; `./mvnw -q verify` passou |
| S07-T06A | Escolha manual da primeira fatura no cadastro | CARD-03 | S07-T05C2 | Concluída | Data preservada, fatura escolhida e conflito com pagamento ativo; `./mvnw -q verify` passou |
| S07-T06B | Concorrência e isolamento em operações de cartão | CARD-03 | S07-T06A | Concluída | Duas realocações: 200/409, histórico único e 404 cruzado; `./mvnw -q verify` passou |
| S07-T06C | Aceites integrados CARD-01–04 | CARD-01–04 | S07-T06B | Concluída | Fevereiro, dueMonth, pagamento, reabertura e previsões; `./mvnw -q verify` passou |
| S08-T01 | Distribuir orçamento por maior sobra em centavos | VIEW-02 | S07-T06C | Concluída | Teste puro de R$ 0,03, soma exata e desempate; `./mvnw -q verify` passou |
| S08-T02A | Agregar receitas/despesas previstas de caixa | VIEW-01 | S08-T01 | Concluída | Totais e saldo aberto via contrato público; `./mvnw -q verify` passou |
| S08-T02B | Agregar faturas por mês de vencimento | VIEW-01/02 | S08-T02A | Concluída | Confirmado, projetado e aberto por dueMonth; `./mvnw -q verify` passou |
| S08-T02C | Agregar caixa realizado e saldos por conta | VIEW-01/02 | S08-T02B | Concluída | Diário, transferências, saldos e asOfDate; `./mvnw -q verify` passou |
| S08-T02D | Consolidar seis metas e diferenças | VIEW-02 | S08-T02C | Concluída | Seis códigos, centavos, gasto/projeção e diferença negativa; `./mvnw -q verify` passou |
| S08-T03 | Listar itens mensais paginados | VIEW-01 | S08-T02D | Concluída | Paginação, ordenação e fatura única com link; `./mvnw -q verify` passou |
| S08-T04 | Cenário integrado de duas carteiras | VIEW-01 | S08-T03 | Concluída | HTTP com duas carteiras, importação, lote, cartão, alerta e rollback; `IntegratedScenarioIT` passou |
| S08-T05 | Aceites finais da visão mensal | VIEW-01/02 | S08-T04 | Concluída | Teste vermelho sem recorrências de caixa, verde após projeção; `./mvnw -q verify` passou |
| S09-T01 | Imagem multi-stage sem privilégios | OPS-01 | S08-T05 | Concluída | `docker build -t carteira-api:spec09 .` passou; Java 21, usuário 10001, sinal TERM |
| S09-T02 | Compose de desenvolvimento e healthchecks | OPS-01/02 | S09-T01 | Concluída | Compose config, stack healthy, readiness HTTP com banco; teste de contrato corrigido |
| S09-T03 | Produção com secrets e HTTPS | OPS-03 | S09-T02 | Concluída | Teste vermelho de configuração, verde; Compose prod healthy, segredos em arquivos, `./mvnw -q verify` passou |
| S09-T04 | CI de verificação, imagem e smoke | OPS-01 | S09-T03 | Concluída | Smoke vermelho por serialização `LocalDate`, verde após dependência runtime; pipeline com verify/build/smoke |
| S09-T05 | Guia de operação e recuperação | OPS-03 | S09-T04 | Concluída | README, correlação segura, OpenAPI/guia e `./mvnw -q verify` |
| S09-T06 | Smoke Compose, persistência e backup | OPS-01–03 | S09-T05 | Concluída | `pg_restore` ausente no script antes da extensão, smoke passou após recriação/reinício/backup |
| S10-T00 | Registrar a Spec 10 no repositório | Contrato de trabalho | S09 | Concluída | Commit `911f68e` |
| S10-T01 | Persistir nome no cadastro e expor no perfil | Cadastro/perfil | S10-T00 | Concluída | `AuthRegistrationIT` via Testcontainers |
| S10-T02 | Edição de perfil e troca de senha | Perfil | S10-T01 | Concluída | `AuthLoginIT`, `AuthRegistrationIT` e `ApiContractIT` com Docker |
| S10-T03 | Tipo de conta, ajuste do saldo e transferências | ACC | S10-T01 | Concluída | `BankAccountsIT`: tipos, ajuste, concorrência, janela de 72h e rollback; contrato atualizado |
| S10-T04 | Tipo fixo na edição e estorno de movimentação | TX | S10-T03 | Concluída | `TransactionsIT`: ambos os sentidos, múltiplas contas, replay, concorrência, datas, isolamento e correção |
| S10-T05 | Metadados de cartão e conta padrão | CARD | S10-T03 | Concluída | `CardsIT`: `0042`, contas alheia/arquivada, cartão antigo e pagamento por outra conta |
| S10-T06 | Snapshot hierárquico e transferência de propriedade | BUD/AUTH | S10-T01 | Concluída | `CategoryIT` e `WalletAccessIT` com Docker: hierarquia, links antigos, permissões, perfil e corrida de remoção |
| S10-T07 | Consulta e confirmação mensal de recorrências | SER/CARD/TX | S10-T04–06 | Concluída | `TransactionsIT` e `CardsIT`: seleção atômica, baixa parcial, concorrência, identidade, mês e fatura |
| S10-T08 | Sincronizar OpenAPI, guia e aceites finais | API | S10-T02–07 | Concluída | `./mvnw -q verify`, 101 integrações, relógio controlado, contrato, migração, cenário integrado, build e smoke |
| S11-T01 | Categoria única e migração de subcategorias | S11-T01 | S10-T08 | Concluída | Migração PostgreSQL, links antigos, replays, 75 testes de integração e contrato |
| S11-T02 | Expor dados efetivos de recorrências desde a primeira ocorrência | S11-T02 | S11-T01 | Concluída | 69 testes de integração, projeção sem efeitos financeiros e contrato atualizado |
| S11-T03 | Editar por mês de referência no fuso da carteira | S11-T03 | S11-T02 | Concluída | 83 testes de integração, Clock, fuso, exceções e proteções |
| S12-T01 | Categoria opcional e limpeza explícita | S12-T01 | S11-T03 | Concluída | HTTP caixa, recorrência e cartão; 73 regressões sem falhas |
| S12-T02 | Recorrência parcelada de cartão | S12-T02 | S12-T01 | Concluída | Grupos, faturas, rollback, migração e idempotência |
| S12-T03 | Orçamento mensal | S12-T03 | S12-T01 | Concluída | Modos, percentuais, centavos e concorrência |
| S12-T04 | Comprometimento e metas | S12-T04 | S12-T02, S12-T03 | Concluída | Despesas, aportes, migração, alertas e reconciliação |

## Entregas verificadas

- S10-T08 parcial: `docker build -t carteira-api:local .` e `bash docker/smoke.sh` passaram com cadastro contendo nome, recriação da API, persistência e restauração isolada.

- S10-T07 adicional: ao mover ocorrência materializada entre meses, a projeção não reaparece no mês anterior; `TransactionsIT` passou com Docker.

- S10-T07 adicional: consulta e confirmação de caixa usam a conta sugerida da ocorrência materializada; `TransactionsIT` passou com Docker sem conta explícita no lote.

- S10-T07 adicional: proteções de data da série usam agora o fuso configurado na carteira; `TransactionsIT` passou com Docker.

- S10-T07 adicional: revisão futura atualiza data e valor de ocorrências materializadas elegíveis; cancelamento e reativação preservam baixas e exceções. `TransactionsIT` passou com Docker.

- S10-T07 adicional: `TransactionsIT` confirmou duas ocorrências selecionadas atomicamente, total correto e ausência de materialização de uma terceira não selecionada.

- S10-T07 adicional: ocorrência de caixa materializada e ainda sem baixa aceita nova edição pelo escopo individual; `TransactionsIT` passou com Docker.

- S10-T05 adicional: `CardsIT` confirmou que dígitos numéricos JSON são rejeitados e `0042` textual preserva zeros.

- S10-T07 parcial: compra recorrente cancelada aparece como `CANCELLED` na consulta, em vez de voltar a parecer elegível; `CardsIT` passou com Docker.

- S10-T07 parcial: projeção mensal encontra também índice posterior antecipado para antes do primeiro vencimento; `TransactionsIT` passou com Docker e a consulta para após as últimas exceções/revisões.

- S10-T07 parcial: materializador passou a localizar ocorrências antecipadas para mês anterior ao início original da série; `TransactionsIT` passou com Docker.

- S10-T07 parcial: projeções da visão mensal aplicam descrição e meta da revisão futura de caixa; `TransactionsIT` e `MonthlyOverviewIT` passaram com Docker.

- S10-T07 parcial: edição `THIS_ONLY` de recorrência de caixa aceita descrição e classificação, materializa sem baixa e aparece como `TO_CONFIRM`; `TransactionsIT` passou com Docker. Revisão `THIS_AND_FUTURE` de descrição/classificação de caixa foi implementada e validada na projeção e materialização, preservando exceção individual. Edição individual e futura de descrição/classificação em cartão também foi validada com `CardsIT`, inclusive no lançamento confirmado.

- S10-T07 parcial: `TransactionsIT` confirmou que ocorrência materializada pelo processador sem baixa continua `TO_CONFIRM` e é confirmada uma vez em reenvios concorrentes.

- S10-T02 adicional: `AuthLoginIT` confirmou edição parcial, normalização de e-mail e login com o novo endereço e a nova senha.

- S10-T07 parcial: `CardsIT` confirmou que a corrida entre confirmação individual e mensal gera uma única compra.

- S10-T07 parcial: `CardsIT` confirmou que a consulta mensal após confirmação mostra estado `CONFIRMED` e fatura escolhida manualmente. `TransactionsIT` confirmou uma única baixa na corrida entre seleção e lote mensal.

- S10-T07 parcial: consulta mensal de cartão restringida a séries `RECURRING`, excluindo parcelas de compras. `./mvnw -q -Dit.test=CardsIT verify` passou com Docker.

- S10-T07 parcial (confirmação): POST selecionado com chave idempotente, validação da seleção sob locks e transação por origem; teste confirma caixa, replay, seleção inválida sem materialização e cartão sem saída bancária. `./mvnw -q -Dit.test=TransactionsIT,CardsIT,ApiContractIT verify` passou com Docker. `TransactionsIT` também confirmou reenvios simultâneos da mesma chave com um único efeito bancário. Consulta após confirmação de caixa foi validada; faltam corrida com outras rotas, estados históricos e validação de alocação manual de cartão.

- S10-T07 parcial (consulta mensal): rota GET consulta projeções e ocorrências de caixa e cartão por mês previsto; `TransactionsIT`, `CardsIT` e `ApiContractIT` passaram com Docker. Ainda faltam testes de estados persistidos/cancelados, isolamento e a confirmação selecionada atômica.

- Verificação intermediária: `./mvnw -q verify` passou com Docker após as migrações e mudanças realizadas; não fecha a Spec 10, que ainda tem critérios e confirmação mensal pendentes.

- S10-T07 parcial (parcelas): consulta de movimentação materializada retorna `seriesId`, `occurrenceIndex` e `installmentCount`; `TransactionsIT` e `ApiContractIT` passaram com Docker. `CardsIT` confirmou vínculo `seriesId`/`occurrenceIndex` em compras recorrentes na fatura; parcelas já expõem grupo, número e quantidade.

- S10-T04 parcial (estorno): nova movimentação oposta quitada, vinculada à origem e compensada nas contas das baixas; `TransactionsIT` cobre despesa em duas contas e tentativa repetida; `./mvnw -q -Dit.test=TransactionsIT,ApiContractIT verify` passou com Docker. `TransactionsIT` também cobriu estorno de receita sem meta, data futura inválida, replay e edição descritiva posterior. Edição financeira posterior foi validada com correção de baixa, saldo atualizado e vínculo preservado; testes cobrem concorrência, data anterior e isolamento entre carteiras.

- S10-T03 parcial (edição de transferência): prazo de 72 horas, correção de ambas as pernas e vínculo histórico de correções; `BankAccountsIT` cobre alteração de valor, saldos e bloqueio após prazo, e `ApiContractIT` cobre a rota. `./mvnw -q -Dit.test=BankAccountsIT,ApiContractIT verify` passou com Docker. `BankAccountsIT` também confirmou aceitação antes e rejeição depois de 72 horas e edição repetida sem novo efeito. Falha injetada na segunda perna também confirmou rollback integral da correção.

- S10-T05 parcial: cartão aceita e retorna bandeira, quatro dígitos como texto e conta padrão ativa da mesma carteira; `CardsIT`, `IntegratedScenarioIT` e `ApiContractIT` passaram com Docker. `CardsIT` também rejeitou conta padrão alheia ou arquivada e confirmou leitura com metadados nulos. `CardsIT` confirmou pagamento com outra conta ativa sem debitar a conta padrão. A suíte completa anterior falhou no cenário integrado por data antiga de transferência; cenário atualizado para data do servidor e teste específico passou.

- S10-T06 parcial (hierarquia): exportação inclui subcategorias ativas e importação cria ou identifica subcategorias por categoria, aceitando snapshots antigos de nomes. `./mvnw -q -Dit.test=CategoryIT,ApiContractIT verify` passou com Docker, incluindo importação e repetição. `CategoryIT` também confirmou categoria existente, coincidência arquivada e leitura de snapshot legado.

- S10-T06 parcial (membros e propriedade): listagem inclui dono e participantes com nome e papel; troca versionada sob lock preserva antigo dono como membro. `./mvnw -q -Dit.test=ApiContractIT,WalletAccessIT verify` passou com Docker. `WalletAccessIT` confirmou a corrida entre troca de dono e remoção com um único vencedor e dono válido; a listagem também reflete atualização do perfil feita por HTTP.

- S10-T03 parcial (criação de transferência): data definida no servidor, data informada diferente de hoje rejeitada e descrição persistida com padrão; `BankAccountsIT` e `ApiContractIT` passaram com Docker. Edição em 72 horas permanece pendente.

- S10-T04 parcial: edição existente rejeita `type`; `TransactionsIT` confirmou tentativas nos dois sentidos e preservação da movimentação. `./mvnw -q -Dit.test=TransactionsIT,ApiContractIT verify` passou com Docker; contrato e guia atualizados. Estorno integral permanece pendente.

- S10-T03 parcial (ajuste de saldo): comando versionado e idempotente registra diferença assinada no diário; `BankAccountsIT` cobre ajuste positivo, negativo e replay; `ApiContractIT` valida a rota. `./mvnw -q -Dit.test=BankAccountsIT,ApiContractIT verify` passou com Docker. `BankAccountsIT` também confirmou que ajuste zero não grava evento nem incrementa versão. `BankAccountsIT` também confirmou rejeição em conta arquivada e ausência de receitas/despesas artificiais na visão mensal. `BankAccountsIT` confirmou serialização com uma transferência concorrente e um único ajuste.

- S10-T03 parcial (tipo de conta): migração define `CHECKING` para contas existentes; criação, consulta e edição aceitam os três tipos. `./mvnw -q -Dit.test=BankAccountsIT,ApiContractIT verify` passou com Docker. Permanecem ajuste de saldo e transferências.

- S10-T01–T02: cadastro com nome, edição de perfil de conta antiga, conflito de e-mail com rollback, troca de senha e revogação de sessão; `./mvnw -q -Dit.test=AuthLoginIT,AuthRegistrationIT,ApiContractIT verify` passou com Docker. OpenAPI e guia atualizados.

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
- S02-T04/AUTH-02/03 parcial: `WalletAccessIT` falhou inicialmente em PATCH ainda inexistente; passou após adicionar renomeação, remoção e arquivamento. Usuário removido perde leitura mesmo com JWT válido; membros não administram; carteira arquivada mantém leitura histórica e rejeita alterações. `./mvnw -q verify` passou, com OpenAPI e guia atualizados.
- S03-T01/BUD-01: `BudgetTargetsIT` falhou inicialmente com 401 no caminho inexistente; passou após Flyway V7, restrições SQL de faixa/soma e troca transacional com bloqueio da carteira. Verifica padrão, isolamento, 99,99% e 100,01%, código duplicado, `If-Match` e duas escritas concorrentes; uma vence, outra recebe 409. `./mvnw -q verify` passou com documentação das rotas.
- S03-T02A/BUD-03 parcial: `CategoryIT` falhou inicialmente com 401 no caminho inexistente; passou após serviço transacional e rotas de criação/listagem. Confirma NFC, unicidade por carteira sem distinção de caixa, leitura de membro e 403 ao tentar criar. `./mvnw -q verify` passou com OpenAPI e guia.
- S03-T02B/BUD-03 parcial: `CategoryIT` falhou inicialmente com 401 no PATCH inexistente; passou após renomeação e arquivamento transacionais com `If-Match`. A categoria arquivada deixa a lista padrão, permanece no histórico e recusa nova alteração. `./mvnw -q verify` passou com OpenAPI e guia.
- S03-T02C1/BUD-03 parcial: `CategoryIT` falhou inicialmente com 401 na rota inexistente; passou após Flyway V8 e criação/listagem de subcategorias. Testa nome NFC e duplicidade, leitura de membro, 403 em escrita de membro e FK composta rejeitando carteira divergente. `./mvnw -q verify` passou com documentação das rotas.
- S03-T02C2/BUD-03 parcial: `CategoryIT` falhou inicialmente com 401 no PATCH inexistente; passou após renomeação e arquivo de subcategoria com `If-Match`. A listagem com `includeArchived` preserva o registro, enquanto a listagem padrão o oculta. `./mvnw -q verify` passou com OpenAPI e guia.
- S03-T03A/BUD-02/03 parcial: `CategoryIT` falhou inicialmente com 401 na exportação inexistente; passou após Flyway V9 e emissão/revogação do link. Testa token de 256 bits, hash persistido em vez de segredo, snapshot imutável após renomear origem e revogação registrada. `./mvnw -q verify` passou com OpenAPI e guia.
- S03-T03B/BUD-02/03 parcial: `CategoryIT` falhou inicialmente com 401 na importação inexistente; passou após cópia transacional com IDs novos, deduplicação por nome e retorno de itens criados/ignorados. Testa snapshot após renomeação na origem, repetição, token expirado/revogado e 403 para membro. `./mvnw -q verify` passou com OpenAPI e guia.
- S04-T01A/ACC-01 parcial: `BankAccountsIT` falhou inicialmente com 401 na rota inexistente; passou após Flyway V10 e abertura que grava `OPENING` no diário junto da conta. Duas contas de R$ 1.000,00 e R$ 100,00 somam R$ 1.100,00 pelo diário até hoje local, sem tipo de receita. `./mvnw -q verify` passou com OpenAPI e guia.
- S04-T01B/ACC-01 parcial: `BankAccountsIT` falhou inicialmente na leitura de conta ainda não implementada; passou após GET individual e extrato filtrável por datas. O extrato de abertura exibe `OPENING`; filtro vazio não altera o total global. `./mvnw -q verify` passou com OpenAPI e guia.
- S04-T01C1/ACC-03 parcial: `BankAccountsIT` falhou inicialmente no PATCH inexistente; passou após renomeação com `If-Match`, transação e auditoria. Saldo inicial permanece fixo e versão antiga retorna 409. `./mvnw -q verify` passou com OpenAPI e guia.
- S04-T01C2/ACC-03 parcial: `BankAccountsIT` falhou inicialmente no DELETE inexistente; passou após arquivo com saldo zero e reativação por dono, ambos versionados. Membro recebe 403; conta com saldo não é arquivada; histórico e extrato permanecem legíveis. `./mvnw -q verify` passou com OpenAPI e guia.
- S04-T01D/ARQ-03: testes de abertura e importação falharam porque uma repetição retornava novo ID/estado; passaram após `Idempotency-Key` obrigatório e resposta salva transacionalmente. Abertura com mesma chave/carga retorna a conta original; carga distinta retorna 409; importação repete a lista de criados original. Autorização atual é checada antes do replay. `./mvnw -q verify` passou com OpenAPI e guia.
- S04-T02A/ACC-01/02 parcial: `BankAccountsIT` falhou inicialmente na rota de transferência inexistente; passou após Flyway V11 e comando idempotente que grava débito/crédito na mesma transação. A=1.000, B=100 viram 800/300, total 1.100; repetição não duplica e conta de outra carteira retorna 404 sem nova perna. `./mvnw -q verify` passou com OpenAPI e guia.
- S04-T02B/ACC-02 parcial: `BankAccountsIT` falhou inicialmente na listagem inexistente; passou após GET paginado e reversão idempotente. Reversão compensa as duas pernas, restaura saldos e mantém quatro entradas históricas; nova chave é rejeitada após reversão. `./mvnw -q verify` passou com OpenAPI e guia.
- S04-T02C/ACC-02: novo teste de robustez encontrou 401 inesperado em falha injetada no banco, causado pelo encaminhamento de erro sem handler; corrigido para `500 INTERNAL_ERROR` sem detalhe sensível. Duas requisições simultâneas da mesma chave produzem um par, e falha forçada na segunda perna faz rollback integral e libera a chave para repetição. `./mvnw -q verify` passou com OpenAPI e guia atualizados.
- S05-T01A/TX-01 parcial: `TransactionsIT` falhou inicialmente sem rota; passou após Flyway V12, validação de classificação por carteira/categoria e criação/listagem idempotentes de pendências. Despesa sem meta recebe 422, receita sem meta é válida, subcategoria de outra carteira falha sem criar item. `./mvnw -q verify` passou com OpenAPI e guia.
- S05-T01B/TX-01: `TransactionsIT` falhou inicialmente porque `initialSettlement` era ignorado; passou após Flyway V13 e diário bancário transacional. Um item de 120 com baixa inicial de 50 fica `PARTIAL` e débito de 50; conta inválida desfaz a criação. O teste adicional de filtro parcial falhou antes da correção da consulta agregada e passou depois. `./mvnw -q verify` passou com OpenAPI e guia.
- S05-T02A/TX-02 e ACC-03: `TransactionsIT` falhou inicialmente na rota de baixa inexistente; passou após POST idempotente, lock da movimentação e diário bancário. Uma despesa de 120 recebe 50 no mês anterior e 70 no atual, passa por `PARTIAL` e `SETTLED` com `settledLate=true`; conta sugerida arquivada recebe 422 e outra ativa liquida. `./mvnw -q verify` passou com OpenAPI e guia, fechando ACC-03 da Spec 04.
- S05-T02B/TX-04 parcial: `TransactionsIT` falhou inicialmente no estorno inexistente; passou após compensação bancária na data informada, marcação reversível da baixa e recomputação de saldo aberto. Segunda tentativa com nova chave recebe 409; histórico mantém duas entradas. `./mvnw -q verify` passou com OpenAPI e guia.
- S05-T03A/TX-04 parcial: `TransactionsIT` falhou inicialmente no PATCH inexistente; passou após edição versionada de descrição, data e classificação. Item quitado aceita edição descritiva sem alterar seus efeitos; versão antiga recebe 409. `./mvnw -q verify` passou com OpenAPI e guia.
- S05-T03B1/TX-04 parcial: `TransactionsIT` falhou inicialmente no DELETE inexistente; passou após Flyway V14 e cancelamento lógico com compensação de todas as baixas ativas na data informada. Saldo bancário é restaurado, histórico permanece e segunda tentativa recebe 409. `./mvnw -q verify` passou com OpenAPI e guia.
- S05-T03B2/TX-04 parcial: `TransactionsIT` falhou inicialmente porque PATCH rejeitava correção; passou após validação de valor final e reversão/substituição atômica de uma baixa ativa. Redução abaixo do total ativo recebe 422; correção de 60 para 40 junto com valor 70 atualiza diário e mantém dois registros de baixa. `./mvnw -q verify` passou com OpenAPI e guia.
- S05-T04A/TX-03 parcial: `TransactionsIT` falhou inicialmente na rota de lote inexistente; passou após seleção por IDs com lock ordenado e baixa integral de cada saldo aberto. Dois itens de 30/40 geram total 70, repetição da mesma chave não duplica e ID de receita em lote de despesa recebe 422 sem efeito novo. `./mvnw -q verify` passou com OpenAPI e guia.
- S05-T04B/TX-03 parcial: `TransactionsIT` falhou inicialmente com `422 INVALID_BATCH` no seletor mensal; passou após seleção pelo mês da data prevista com bloqueio de linhas ordenado. Item parcial de 40 com 10 já pagos quita apenas 30; mês com 30 pendentes totaliza 60; mês vazio responde zero sem conta. `./mvnw -q verify` passou com OpenAPI e guia.
- S05-T04C/TX-03/04 parcial: `TransactionsIT` confirmou que duas requisições simultâneas com a mesma chave retornam a mesma resposta e criam só uma baixa. O teste falhou inicialmente com `401 UNAUTHENTICATED` para elemento `null` em `overrides`; depois da validação no controlador retorna `422 INVALID_BATCH` sem efeito bancário adicional. `./mvnw -q verify` passou com OpenAPI e guia.
- S05-T04D/AUTH-02/BUD-03: `WalletAccessIT` confirma Alice dona de A e membro de B, criação de conta em B, 403 nas quatro operações de dono e 404 para estranho. `TransactionsIT` confirma 422 sem novo item quando subcategoria pertence a outra categoria da mesma carteira; o caso de outra carteira já existia. `./mvnw -q verify` passou com PostgreSQL real.
- S06-T01A/SER-01 parcial: `SeriesCalendarTest` falhou na compilação pela ausência de `SeriesCalendar`; passou após calendário que preserva dia-âncora em meses curtos e anos bissextos, e divisão em centavos com sobras nos primeiros índices. `./mvnw -q verify` passou.
- S06-T01B/SER-03 parcial: `SeriesSchemaIT` falhou inicialmente porque `transaction_series` não existia. Flyway V15 cria série e vínculo opcional de `cash_transaction`, com FK composta por carteira e unicidade de índice por série. O teste rejeita duplicata e referência cruzada; `./mvnw -q verify` passou com PostgreSQL real.
- S06-T02A/SER-01 parcial: `TransactionsIT` falhou inicialmente porque a rota de série não existia; após API de criação/leitura, 100,00/3 gera 33,34/33,33/33,33 nas datas 31/01, 28/02, 31/03, sem efeito bancário. Replay da chave não duplica as três linhas. Um ajuste do teste trocou extração gulosa de ID por primeiro campo `id` da resposta. `./mvnw -q verify` passou com OpenAPI e guia.
- S06-T02B/SER-01 parcial: `TransactionsIT` falhou com `422 INVALID_SERIES` para recorrência; passou após projeções bimestrais sem gravar `cash_transaction`. O teste seguinte mostrou datas como arrays no POST; o controlador passou a serializar ISO. `./mvnw -q verify` passou com OpenAPI e guia. Projeção sem limite mostra apenas 12 itens iniciais até que S06-T03 acrescente consulta por intervalo.
- S06-T03A/SER-03/TX-03: `TransactionsIT` falhou porque lote de janeiro devolvia zero para série recorrente não materializada; passou após materializar a ocorrência do mês em transação, com série bloqueada e `ON CONFLICT` por índice. Nenhuma movimentação era persistida antes do lote, apenas uma após, e o diário só recebeu o débito da liquidação. `./mvnw -q verify` passou com OpenAPI e guia do lote atualizados.
- S06-T03B/SER-03: `TransactionsIT` falhou porque GET ignorava `from`/`to` e mostrava só as primeiras doze projeções; passou após consulta por janela de até dois anos, sem escrita. Duas liquidações mensais concorrentes com chaves distintas produziram uma ocorrência e uma baixa. `./mvnw -q verify` passou com OpenAPI e guia atualizados.
- S05-T04F/TX-03/04: `TransactionsIT` recebeu em lote duas receitas do mês (70,00) e confirmou saldo bancário; dois pagamentos concorrentes de 70,00 contra despesa de 100,00 retornaram 201/422, com uma baixa de 70,00 e 30,00 ainda abertos. `./mvnw -q verify` passou, fechando os aceites da Spec 05.
- S06-T04A/SER-02 parcial: `TransactionsIT` falhou porque PATCH da ocorrência não existia; passou após Flyway V16, exceção por índice e versão da série. Um segundo vermelho mostrou que o lote ignorava cancelamento; após integrar exceções ao materializador, janeiro cancelado retorna lote vazio sem criar `cash_transaction`. `./mvnw -q verify` passou com OpenAPI e guia.
- S06-T04B1/SER-02 parcial: `TransactionsIT` falhou com 422 ao pedir THIS_AND_FUTURE; passou após Flyway V17 e resolução de revisão por índice, preservando janeiro/fevereiro e recalculando maio/julho com nova âncora e intervalo. O materializador usa a mesma resolução. `./mvnw -q verify` passou com OpenAPI e guia.
- S06-T04B2/SER-02 parcial: `TransactionsIT` falhou ao tentar reativar pivô cancelado; passou após admitir substituição e ordenar revisões pela versão da série, com Flyway V18. Exceção individual no índice 4 manteve valor 25,00 após cancelar e reativar a revisão a partir do índice 3. `./mvnw -q verify` passou com OpenAPI e guia.
- S06-T04B3/SER-02 parcial: `TransactionsIT` falhou porque a revisão não informava IDs protegidos; passou após a resposta incluir `protectedOccurrenceIds` para ocorrências passadas ou liquidadas. O teste liquidou a primeira, revisou a série a partir dela e confirmou valor original 20,00, ID protegido e 30,00 na próxima. `./mvnw -q verify` passou com OpenAPI e guia.
- S06-T04C1/SER-02 parcial: `TransactionsIT` falhou com 422 ao cancelar parcela; a primeira implementação retornou 500 por violar o par obrigatório `cancelled_at`/`cancellation_date`, corrigido no mesmo ciclo. O índice 2 fica `cancelled: true`, índices 1/3 continuam, total contratado 100,00 preservado e somente duas parcelas ativas restam. `./mvnw -q verify` passou com OpenAPI e guia.
- S06-T04C2/SER-02 parcial: `TransactionsIT` falhou com 422 ao pedir redistribuição; passou após repartir `futureTotalAmount` somente entre parcelas futuras ativas e não pagas, sob lock. 70,01 nos índices 2/3 vira 35,01/35,00; índice 1 fica 33,34 e total contratado histórico permanece 100,00. `./mvnw -q verify` passou com OpenAPI e guia.
- S06-T04C3/SER-02 parcial: `TransactionsIT` falhou porque o rateio não identificava parcela já parcialmente paga; passou após retornar seu ID em `protectedOccurrenceIds`, mantendo valor 33,33 e diário bancário 90,00. 60,01 foi dividido somente entre índices 1/3 como 30,01/30,00. `./mvnw -q verify` passou com OpenAPI e guia.
- S06-T05A/SER-04 parcial: `TransactionsIT` falhou na rota de aumento ausente; passou após `PATCH .../price-change` com versão, índice e resposta contendo valor anterior, novo, diferença, índice e data. Série de 20,00 desde 10/01/2026 mantém 20,00 no índice 12 e usa 100,00 no índice 13. `./mvnw -q verify` passou com OpenAPI e guia.
- S06-T05B/SER-04 parcial: `TransactionsIT` falhou com 422 para `effectiveFrom`; passou após escolher a primeira ocorrência com data prevista igual/posterior à vigência, aceitando exatamente um seletor (`fromOccurrenceIndex` ou `effectiveFrom`). Vigência 01/02/2027 selecionou índice 2 em 10/02/2027; janeiro permaneceu 20,00, fevereiro virou 30,00. `./mvnw -q verify` passou com OpenAPI e guia.
- S06-T05C/SER-04 parcial: `AlertsIT` com `Clock` fixo em 15/12/2026 falhou porque `/alerts` ainda não existia; passou após Flyway V19, geração atômica de alerta por série/revisão em aumento e GET autorizado de alertas ativos. Aumento 20,00→100,00 no índice 13 de 10/01/2027 gerou uma linha com diferença 80,00. `./mvnw -q verify` passou com OpenAPI e guia.
- S06-T05D/SER-04 parcial: `AlertsIT` falhou porque duas revisões do mesmo índice deixavam dois alertas ativos; passou após retirada transacional dos anteriores. A revisão substituta mostra diferença 10,00 e retira a de 80,00; cancelamento futuro deixa GET vazio, mas preserva duas linhas históricas com `withdrawn_at`. `./mvnw -q verify` passou com OpenAPI e guia.
- S06-T06/SER-03/04: `DailyProcessingIT` falhou na compilação pela ausência do processador; passou após Flyway V20 persistir mudanças agendadas/cursor e serviço transacional processar até 31 dias por bloco. Com relógio em 15/02/2027 e cursor 01/01, primeira execução avança até 01/02, segunda até 15/02 e cria um único alerta de março; repetição não duplica. Scheduler percorre carteiras ativas às 02:00 UTC com limite de blocos por rodada. `./mvnw -q verify` passou com guia/OpenAPI de alertas atualizados.
- S07-T01A/CARD-01 parcial: `CardCalendarTest` falhou na compilação pela ausência do calendário; passou após fechamento inclusivo e vencimento no primeiro dia configurado estritamente posterior, com ajuste ao último dia de fevereiro comum/bissexto. `./mvnw -q verify` passou.
- S07-T01B/CARD-04 parcial: `CardsIT` falhou inicialmente em `/cards` inexistente; a primeira execução verde encontrou import não usado no Checkstyle, corrigido no mesmo ciclo. POST idempotente, GET lista/detalhe, limite inicial 1000,00, ciclo aberto e 404 a estranho passaram com PostgreSQL real. `./mvnw -q verify` passou com OpenAPI e guia.
- S07-T01C1/CARD-02 parcial: `CardsIT` falhou no PATCH ainda inexistente; passou após edição transacional com `If-Match`, nome/limite imediato e nova versão. 1000,00→1500,00 atualiza `availableLimit` sem compra, repetição com versão antiga retorna 409. `./mvnw -q verify` passou com OpenAPI e guia.

## Decisões e bloqueios

- S08-T04/VIEW-01: `IntegratedScenarioIT` percorreu login/CSRF, duas carteiras, importação, transferências, lotes idempotentes, duas baixas, cartão parcelado, realocação, fatura parcial, alerta único e rollback de lote cruzado. PostgreSQL Testcontainers passou.
- S08-T05/VIEW-02: recorrências de caixa ausentes produziram teste vermelho; projeção por contrato público do módulo de séries entrou nos totais, metas e itens sem duplicar materializações. `./mvnw -q verify` passou e a tag local `spec-08` foi criada.
- S09-T01–03/OPS-01/03: Dockerfile multi-stage Java 21 com usuário 10001, Compose com Postgres 17.12 e volume, readiness com banco, perfil de produção com HTTPS obrigatório, chave JWT de arquivo e cookies Secure. `docker compose config --quiet`, stack dev e stack prod healthy passaram; produção não publica Postgres nem senha por variável de ambiente.
- S09-T04–06/OPS-01–03: CI faz verify, valida Compose, build e smoke. Smoke inicialmente falhou no runtime por módulo Jackson `LocalDate` ausente e passou após correção. O cenário final confirmou dados após recriação da API e reinício do Postgres, e `pg_restore` em `carteira_restore` preservou a movimentação. `./mvnw -q verify`, build da imagem e smoke final passaram.
- Sem bloqueios pendentes. Imagem não foi publicada em registry; a publicação depende do destino/credenciais do projeto, fora do escopo local solicitado.

- Pacote Java `br.com.carteira`; Spring Boot 4.0.10 e Spring Modulith 2.0.10.
- Maven Central só está acessível por comando escalado neste ambiente; o download de Modulith 2.0.10 foi comprovado.
- Critérios que dependem de funcionalidades de specs posteriores só serão fechados depois da evidência integrada correspondente.
- A validação de autorização na repetição é um argumento obrigatório do serviço de idempotência e roda antes de buscar a resposta salva. Os chamadores devem fornecer a checagem de acesso atual.
- S02-T01 foi reduzida a cadastro e CSRF para manter a fatia pequena; o login e a limitação de tentativas passaram para S02-T02, sem alterar dependências.
- S02-T02 foi reduzida a login JWT e `/auth/me`; refresh, logout e rate limit estão em S02-T02R, antes das carteiras.
- S02-T03 foi reduzida a criar/listar/ler carteiras; inclusão de membros está em S02-T03M e remoção/arquivamento em S02-T04.
- A chave RSA é gerada na inicialização no perfil atual; a leitura obrigatória de segredo persistente no perfil de produção será implementada na Spec 09. Reiniciar a aplicação invalida access tokens atuais nesta fase.
- A tag `spec-03` fica pendente até a Spec 05 testar vínculo de despesa com subcategoria de outra carteira/categoria, critério BUD-03 cruzado. A mesma regra vale para aceites cruzados da Spec 02.
- ACC-03 da Spec 04 foi comprovado na S05-T02A; a tag local `spec-04` deve ser criada após o commit dessa tarefa.
- Auditoria de contrato detectou que os POSTs de abertura de conta e importação de categorias ainda não aplicavam `Idempotency-Key` de ARQ-03; S04-T01D corrigiu ambos antes de transferências.

## Cartões — preferência remota e ajustes de fatura

- CC-FU-01 — Validado. Commit `ceb6b72627a2a961c513f3f58afb4f702fbd2583` (`feat(cards): persist wallet card preferences (CC-FU-01)`). Migration V49 e GET/PUT/DELETE persistem uma preferência por usuário/carteira; `CardsIT` valida troca, remoção, isolamento, permissões, cartão de outra carteira e meta em parcelas/recorrências. `./mvnw verify` passou com Docker: 146 testes de integração, zero falhas/erros/ignorados e Checkstyle zero.
- CC-FU-02 — Bloqueado para validação integrada. Commit frontend `22994acc36d6d781550929317309419d99048d17` ajusta os estados do modal e posiciona a ação coletiva após a lista; E2E preparado cobre fatura vazia, lote de 101 origens, meta e limite. Lint, unitários, build e visual passaram, mas o E2E real aguarda API alcançável pelo runner.
- CC-FU-03 — Bloqueado para validação integrada. Commit frontend `3c5a40aa195a1803b5b1d376c7ddc87b1550d5d9` cobre seletor, destaque, persistência, remoção, troca, recarga, cartão indisponível e prefill. `npm run lint`, `npm test` (14/14), `npm run build` e Playwright visual (8/8 desktop/celular) passaram; E2E de API real ainda não executado.
- CC-FU-04 — Bloqueado pelo ambiente. Pelo runner, `curl --fail --silent --show-error --max-time 5 http://127.0.0.1:8080/v3/api-docs.yaml` retornou `curl: (7)`, HTTP 000; `docker compose exec -T api sh -lc 'echo contract-route-probe'` foi negado por `permission denied` em `/var/run/docker.sock`. `docker compose ps --all` mostrou API/Postgres saudáveis, sem provar acesso do runner. Próxima ação: liberar o socket Docker ao runner ou executar Playwright na rede do Compose; confirmar POST com `closingMonth` e rodar os E2E desktop/celular com dados isolados.
