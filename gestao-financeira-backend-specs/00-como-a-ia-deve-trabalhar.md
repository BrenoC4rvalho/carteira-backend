# Spec 00 — Como a IA deve implementar

## Objetivo

Entregar o backend funcional da primeira versão seguindo as Specs 01 a 09. Trate as regras e exemplos de aceitação como requisitos executáveis. Preserve o trabalho existente no repositório e use os comandos do próprio projeto quando já houver uma base compatível.

O pedido inicial para executar esta spec autoriza a implementação das Specs 01 a 09 na mesma sessão de trabalho. Ao concluir uma etapa, inicie a próxima automaticamente. Use atualizações de progresso durante a execução e deixe o resumo de entrega para a conclusão do pacote ou para um bloqueio que impeça qualquer avanço autorizado.

## Divisão em tarefas

- Antes de começar cada spec, divida seu escopo em tarefas pequenas, ordenadas por dependência e com resultado verificável. Prefira fatias verticais que entreguem um comportamento pela API, com persistência, autorização e teste de integração quando aplicável.
- Dê a cada tarefa um ID estável, como `S02-T01`. Registre em `PROGRESSO.md` o objetivo, os IDs dos critérios de aceitação cobertos, as dependências e a verificação esperada. Quebre uma tarefa em partes menores se ela contiver comportamentos que possam ser entregues e testados separadamente.
- Execute uma tarefa por vez. Ao retomar, confira `PROGRESSO.md`, o histórico e o diff para identificar o que está em andamento e quais tarefas já têm commit. Preserve os IDs e ajuste as dependências das tarefas ainda abertas se o plano mudar.

## Registro de progresso

Na primeira execução, crie `PROGRESSO.md` na raiz do repositório do backend e mantenha-o junto ao código. Se já existir, leia o arquivo e confira o estado com os arquivos, alterações do Git e testes do repositório antes de retomar. Preserve alterações locais e evidências de etapas já verificadas.

Use esta estrutura no arquivo:

```markdown
# Progresso da implementação

## Em andamento

- Spec e ID da tarefa atual
- Critério de aceitação em execução
- Última verificação e resultado
- Próxima ação concreta

## Estado das specs

| Spec | Estado | Evidência ou próximo passo |
| --- | --- | --- |
| 01 | Pendente | Preparar a base do projeto |
| 02 | Pendente | Autenticação e carteiras |
| 03 | Pendente | Metas e categorias |
| 04 | Pendente | Contas e transferências |
| 05 | Pendente | Movimentações e liquidações |
| 06 | Pendente | Recorrências, parcelas e alertas |
| 07 | Pendente | Cartões e faturas |
| 08 | Pendente | Visão mensal e aceitação |
| 09 | Pendente | Docker, CI e deploy |

## Tarefas por spec

| ID | Objetivo | Critérios | Depende de | Estado | Verificação |
| --- | --- | --- | --- | --- | --- |
| S02-T01 | Cadastro de usuário | AUTH-01, CSRF no cadastro | Base da Spec 01 | Pendente | Teste HTTP do cadastro com e sem CSRF |

## Entregas verificadas

- Spec, critérios, arquivos relevantes, testes, comandos e resultados

## Decisões e bloqueios

- Decisão ou problema, impacto, tentativas e condição para retomar
```

Use os estados `Pendente`, `Em andamento`, `Bloqueada` e `Concluída` para specs e tarefas. A linha `S02-T01` é um exemplo de preenchimento. Atualize o arquivo antes de começar uma tarefa e após cada verificação relevante. Registre também o ponto de retomada quando uma falha ou interrupção deixar trabalho parcial. Marque uma spec como `Concluída` somente após comprovar seus critérios e passar `./mvnw verify`. Se uma regressão invalidar essa evidência, reabra a spec e registre a falha.

## Ciclo de execução

1. Selecione a primeira spec incompleta com dependências satisfeitas, de acordo com a ordem abaixo. Planeje as tarefas dessa spec e marque a primeira tarefa elegível em `PROGRESSO.md`.
2. Execute o ciclo vermelho, verde e refatoração para os critérios da tarefa. Atualize o OpenAPI e o guia do frontend se houver mudança de rota ou contrato. Rode os testes da tarefa e os impactados, revise o diff, atualize `PROGRESSO.md` com o resultado e faça o commit correspondente. Com o commit confirmado, inicie a próxima tarefa elegível automaticamente.
3. Ao fechar a última tarefa da spec, execute `./mvnw verify` e as verificações específicas antes de criar o commit de fechamento. Registre a spec como concluída no progresso incluído nesse commit e crie a tag da spec. Volte ao passo 1 com a próxima spec. Prepare a CI na primeira etapa conforme a ordem abaixo e mantenha a Spec 09 em aberto até a validação final do Docker e do deploy.
4. Diante de uma falha, diagnostique e tente corrigir dentro do escopo. Se houver um bloqueio real, identifique as partes dependentes, registre o que falta e continue as partes independentes. Retome as pendências assim que o bloqueio for resolvido. Se não houver trabalho independente, informe a condição exata para prosseguir.
5. Encerre quando as Specs 01 a 09 estiverem concluídas, seus commits e tags estiverem confirmados e o `verify`, o cenário integrado e o smoke test do Docker Compose tiverem passado. Registre os resultados finais com a última tarefa.

## Commits e tags

- Faça um commit local por tarefa validada, em inglês, com o ID no assunto. Exemplo `feat(auth): add user registration (S02-T01)`. Inclua código, migrações, testes e documentação da API conforme aplicável, junto da atualização de `PROGRESSO.md`. O ID no assunto permite localizar o commit sem registrar seu próprio hash no arquivo.
- Antes de cada commit, confira o status e o diff staged. Adicione seletivamente os arquivos ou trechos da tarefa. Preserve mudanças e arquivos de terceiros, e respeite os hooks do repositório. Se o commit falhar, registre a pendência e corrija antes de considerar a tarefa entregue.
- Crie uma tag Git anotada por spec concluída, no commit validado de fechamento. Use `spec-01`, `spec-02` e assim por diante, ou o padrão existente do repositório. Exemplo `git tag -a spec-02 -m "Complete spec 02: authentication and wallets"`. Na retomada, verifique tags já presentes e preserve-as. Se uma correção exigir novo marco, use sufixo de revisão, como `spec-02-r2`.
- Commits e tags fazem parte do fluxo local. Enviar para um remoto exige pedido separado.

## Ordem de execução

1. Leia o índice, esta spec e as Specs 01 a 09. Inspecione o repositório e suas instruções locais. Identifique o ponto de partida e as dependências entre etapas.
2. Inicie pela base da Spec 01. Prepare Maven Wrapper, Postgres de teste, Flyway, teste de arquitetura e CI mínimo desde o primeiro incremento. Finalize o deploy com a Spec 09.
3. Implemente Specs 02, 03, 04 e 05 em fatias verticais. Cada fatia inclui migração quando necessária, regra de domínio, API, autorização e teste.
4. Implemente o calendário e as séries da Spec 06. Depois implemente a Spec 07, incluindo o uso das regras de série pelas compras no crédito.
5. Implemente a Spec 08 e valide a Spec 09. Rode a verificação completa, corrija falhas e entregue evidências.
6. Ao detectar uma ambiguidade reversível, siga os precedentes destas specs ou registre a decisão adotada. Sinalize contradições que alterem permissões, dinheiro ou histórico e resolva-as antes de implementar a regra afetada.

## TDD obrigatório

- **Vermelho.** Escreva primeiro o cenário observável. Execute-o e confirme que falha pela ausência da regra esperada. Falha de infraestrutura deve ser corrigida antes de contar como evidência.
- **Verde.** Implemente a menor fatia que satisfaz o cenário. Rode o teste direcionado e os testes impactados.
- **Refatoração.** Simplifique a implementação e rode novamente os testes. Antes de concluir cada spec, execute `./mvnw verify`.
- Prefira `@SpringBootTest` com API HTTP, configuração real de Spring Security, Flyway e PostgreSQL via Testcontainers. Use `RANDOM_PORT` e cliente HTTP com cookies nos fluxos de autenticação, concorrência e ponta a ponta. MockMvc com o contexto completo pode cobrir validações HTTP adicionais.
- Use JUnit e AssertJ. Reserve testes unitários para regras puras com muitas combinações, como calendário, centavos e vencimento. Testes de concorrência usam requisições e transações independentes, com sincronização explícita. Teste de HTTP consulta estado persistido após o commit. Use `Clock` injetado para controlar datas.
- Use dados isolados por teste, sem depender da ordem de execução. Teste o banco vazio e a atualização de uma estrutura anteriormente migrada ao alterar esquema já entregue. Use o mesmo major de PostgreSQL do Docker de produção.
- Execute testes unitários com Surefire e integrações `*IT` com Failsafe no `verify`. Comando direcionado de exemplo `./mvnw -Dit.test=WalletAccessIT verify`. A ausência de Docker torna a verificação de integração bloqueada e deve aparecer no relato.

## Documentação da API para o frontend

- Crie `docs/api/openapi.yaml` em OpenAPI 3.1 e `docs/api/guia-frontend.md`. Adicione links para ambos no README do backend. Use o OpenAPI como referência dos contratos e o guia para explicar como combinar os endpoints nos fluxos do produto.
- Para **cada endpoint da aplicação sob `/api/v1`**, documente método, caminho, finalidade, autenticação e papel exigidos, parâmetros de rota e consulta, cabeçalhos, corpo, campos obrigatórios, validações, valores padrão e efeitos da operação. Inclua exemplo de requisição, resposta de sucesso e erros aplicáveis com status HTTP e `code` estável. Declare explicitamente quando a resposta não tem corpo. Documente rotas de saúde no guia de operação.
- Explique no guia como configurar a URL base e a origem, enviar cookies com `credentials: 'include'`, obter e enviar o token CSRF em `X-XSRF-TOKEN`, fazer login, carregar o usuário autenticado, renovar a sessão e sair. Mostre a ordem das chamadas e quando buscar CSRF novamente. Use exemplos em TypeScript com `fetch` e indique como serializar o refresh quando várias requisições recebem 401. Os cookies de autenticação são gerenciados pelo navegador.
- Inclua sequências completas para criar e acessar carteiras, administrar membros, configurar metas, importar categorias, abrir contas e transferir, cadastrar e liquidar movimentações individuais e em lote, editar e cancelar recorrências, consultar alertas e visão mensal, e consultar, pagar parcialmente e realocar compras entre faturas. Use IDs retornados pelos passos anteriores e aponte para as operações correspondentes no OpenAPI.
- Descreva como interpretar paginação, filtros, datas, dinheiro como string decimal e erros de validação. Mostre quando enviar `Idempotency-Key`, como reutilizar a mesma chave e carga ao repetir uma requisição cujo resultado é incerto e como lidar com conflito de versão usando o mecanismo escolhido na Spec 01. Use dados fictícios nos exemplos.
- No `./mvnw verify`, valide o OpenAPI e compare os pares método e caminho documentados com as rotas implementadas sob `/api/v1`. Use os `operationId` como referência estável no guia. Nos testes de integração dos fluxos principais, confira os códigos de resposta e valide exemplos representativos de payload contra o contrato, incluindo sucesso e erro.

## Critério de conclusão

- Todos os critérios de aceitação da fatia têm evidência executável. Mantenha no repositório um mapa simples dos IDs de critérios para os testes correspondentes.
- O teste de arquitetura passa, a migração roda e o lint via Checkstyle passa junto com `./mvnw verify`. Toda rota da API está no OpenAPI, e o guia de integração descreve o fluxo e os exemplos que a usam ou aponta para sua operação na referência.
- Confirme isolamento entre carteiras, integridade financeira após rollback, repetição de comandos e concorrência onde indicados nas specs.
- Na etapa final, execute o smoke test do Docker Compose e o cenário integrado da Spec 08. Registre comandos, resultados e quaisquer pendências verificáveis em cada entrega.
