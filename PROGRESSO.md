# Progresso da implementação

## Em andamento

- Spec 01, S01-T02: PostgreSQL, Flyway, Testcontainers e lint (ARQ-02).
- Última verificação: `./mvnw -q -Dtest=ArchitectureTest test` passou após declarar os oito módulos.
- Próxima ação: escrever teste de inicialização com PostgreSQL real, confirmar falha e configurar persistência.

## Estado das specs

| Spec | Estado | Evidência ou próximo passo |
| --- | --- | --- |
| 01 | Em andamento | S01-T01 |
| 02 | Pendente | Autenticação e carteiras |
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
| S01-T02 | PostgreSQL, Flyway, Testcontainers e lint | ARQ-02 | S01-T01 | Em andamento | Migração com banco real e verify |
| S01-T03 | Restrições de carteira no esquema base | ARQ-02 | S01-T02 | Pendente | Teste de FKs cruzadas |
| S01-T04 | Erros, auditoria, versões e idempotência | ARQ-03 | S01-T03 | Pendente | Teste de concorrência e rollback |
| S01-T05 | Contrato OpenAPI e guia com gate de rotas | ARQ-01–03 | S01-T04 | Pendente | verify e validação de contrato |

## Entregas verificadas

- S01-T01/ARQ-01: `ArchitectureTest` falhou inicialmente porque nenhum módulo existia; passou após a criação dos oito módulos declarados. `./mvnw -q -Dtest=ArchitectureTest test` passou. Maven Wrapper 3.9.12 e CI mínima criados.

## Decisões e bloqueios

- Pacote Java `br.com.carteira`; Spring Boot 4.0.10 e Spring Modulith 2.0.10.
- Maven Central só está acessível por comando escalado neste ambiente; o download de Modulith 2.0.10 foi comprovado.
- Critérios que dependem de funcionalidades de specs posteriores só serão fechados depois da evidência integrada correspondente.
