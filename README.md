# Carteira backend

Backend de gestão financeira em Java 21. A implementação segue as [especificações](gestao-financeira-backend-specs/README.md); o estado das tarefas está em [PROGRESSO.md](PROGRESSO.md).

Contratos de integração: [OpenAPI 3.1](docs/api/openapi.yaml) e [guia do frontend](docs/api/guia-frontend.md).

## Desenvolvimento

Execute `./mvnw verify` para rodar os testes. Os testes de integração usam PostgreSQL 17 via Testcontainers e exigem acesso ao Docker.
