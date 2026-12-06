# Spec 01 — Arquitetura e contratos

## Stack

| Área | Tecnologia |
| --- | --- |
| Linguagem e build | Java 21 LTS, Maven Wrapper com Maven 3.9.x |
| Plataforma | Spring Boot 4.0.x e Spring Modulith 2.0.x, com patches estáveis compatíveis fixados no build |
| HTTP e segurança | Spring MVC, Bean Validation, Spring Security e Spring Security OAuth2 JOSE para JWT |
| Persistência | Spring Data JPA com Hibernate, PostgreSQL 17 e Flyway com suporte a PostgreSQL |
| Testes e lint | JUnit Jupiter, AssertJ, Spring Boot Test, Spring Security Test, Testcontainers, Surefire, Failsafe e Checkstyle |
| Operação | Docker, Compose v2 e Spring Boot Actuator |
| Contrato da API | OpenAPI 3.1 em `docs/api/openapi.yaml` e guia em `docs/api/guia-frontend.md`, conforme Spec 00 |

## Monólito modular

Um artefato Java executável, um processo de aplicação por instância e um banco PostgreSQL. Cada módulo possui API interna pública e mantém sua persistência em pacotes internos. Use Spring Modulith para declarar dependências permitidas e verificar ciclos e acesso a internos. Prefira chamadas síncronas para invariantes que precisam de transação comum.

| Módulo | Responsabilidade | Dependências de negócio permitidas |
| --- | --- | --- |
| `identity` | Identidade, credenciais, sessões e cookies | Nenhuma |
| `wallets` | Carteiras, proprietário, membros e autorização | identity |
| `budget` | Metas da carteira, categorias e links de cópia | wallets |
| `accounts` | Contas, diário bancário e transferências | wallets |
| `schedule` | Calendário, regras de intervalo, centavos das parcelas e aumento programado | Nenhuma, regras puras |
| `transactions` | Receitas, despesas, séries de caixa e liquidações | wallets, budget, accounts, schedule |
| `cards` | Cartões, séries no crédito, compras, faturas e pagamentos | wallets, budget, accounts, schedule |
| `overview` | Visão mensal e consulta agregada de alertas | wallets, budget, accounts, transactions, cards |

Trabalhe com DTOs ou tipos públicos imutáveis na fronteira. Cada módulo grava suas tabelas. Use APIs como `accounts.postEntry` para registrar efeitos bancários de outros módulos na mesma transação. Use adaptadores na composição da aplicação para configuração compartilhada. Um futuro módulo de investimentos terá tabelas e modelo próprios e poderá consultar carteiras e solicitar débitos ou créditos pelas APIs públicas. Nesta versão, mantenha o limite arquitetural sem criar um módulo vazio.

## Dados e HTTP

- Recurso financeiro sempre pertence a `wallet_id`. Consulte por escopo e identifique o ator pela sessão autenticada. Use chave ou restrição única `(wallet_id, id)` e FKs compostas para associações entre recursos da carteira quando aplicável. Inclua índices de carteira e data nos filtros mensais. IDs públicos são UUID.
- Use `BigDecimal` e PostgreSQL `numeric(19,2)` para BRL, valores positivos nos comandos e direção explícita onde aplicável. Envie dinheiro e percentuais no JSON como strings decimais. Rejeite frações de centavo na entrada. Arredondamento de divisões e alocação de centavos segue as specs de parcelamento e visão mensal.
- Use `LocalDate` nos vencimentos e datas financeiras. Use `Instant` UTC para auditoria, tokens e registros técnicos. Fuso IANA da carteira padrão `America/Sao_Paulo`, definido na criação e fixo na primeira versão. Mês usa `YYYY-MM` e intervalo de início inclusivo e fim exclusivo.
- Prefixo `/api/v1`. Rotas sob carteira usam `W = /api/v1/wallets/{walletId}` nesta documentação. Respostas de erro usam `application/problem+json` com `code` estável. Use 400 para payload inválido, 401 para autenticação, 403 para papel insuficiente dentro da carteira ou CSRF, 404 para recursos ausentes ou de outra carteira, 409 para conflito de estado e 422 para regra de negócio inválida. Coleções paginadas por padrão, com limite máximo de 100 e ordenação estável. Validação deve informar o campo ou ID pertinente sem revelar recursos de outra carteira.
- Registre auditoria de comandos financeiros e administrativos com ator, horário, alvo, ação e alterações relevantes na mesma transação. Preserve lançamentos bancários e use compensações para corrigir efeitos financeiros. Versione recursos mutáveis e detecte edição concorrente com uma versão esperada enviada no corpo ou no `If-Match`, de forma consistente na API.
- Exija `Idempotency-Key` em gravações financeiras por POST, transferências, criações de séries e importações. Escopo por ator, carteira e operação. Vincule à carga normalizada e retorne status e corpo da resposta anterior se for a mesma carga. Retorne 409 para carga diferente. Faça autorização atual antes de devolver resposta repetida. Registre o efeito e a resposta na mesma transação e assegure unicidade sob concorrência. Em lotes, bloqueie itens em ordem determinística e valide saldo pendente sob lock.

## Aceitação

- **ARQ-01** O teste `ApplicationModules.of(...).verify()` passa e cobre as dependências declaradas.
- **ARQ-02** A API sobe com migrações reais e o banco rejeita vínculo de conta, categoria ou fatura entre carteiras.
- **ARQ-03** Duas requisições concorrentes com a mesma chave e carga produzem um único efeito. Outra carga com a mesma chave retorna 409. A chave pode ser usada novamente após uma transação que sofreu rollback.
