# Spec 09 — Docker, CI e deploy

## Entregáveis da implementação

| Artefato | Requisito |
| --- | --- |
| `Dockerfile` | Build multi-stage com Maven Wrapper e Java 21, runtime Java 21, usuário sem privilégios e inicialização executável com sinais de parada |
| `.dockerignore` | Excluir Git, builds locais, arquivos de configuração privada e chaves de assinatura |
| `compose.yaml` | Serviços `api` e `postgres`, rede privada, volume nomeado para dados e healthchecks |
| `compose.prod.yaml` | Aceitar imagem da API versionada, secrets do host e porta da API ligada a loopback para proxy HTTPS local |
| `.env.example` | Variáveis e caminhos necessários com placeholders |
| `README.md` do projeto | Guia de desenvolvimento, migração, deploy, backup, restauração e rollback, com links para o OpenAPI e o guia do frontend |
| Pipeline de CI | Rodar lint, testes, verificação modular, validação do OpenAPI e verificação de cobertura das rotas, build de imagem e smoke test isolado. Publicação em registry fica condicionada à configuração do projeto |

## Operação

- Fixe versão das imagens base e do PostgreSQL 17. Use a mesma linha de PostgreSQL no Testcontainers e no Compose. Deixe a implantação repetir a mesma imagem por tag imutável ou digest. Faça o build da imagem depois de `./mvnw verify` na CI.
- Passe senha do banco e chave privada JWT por secrets montados como arquivos. Documente geração e substituição da chave fora do repositório. Documente `APP_PUBLIC_BASE_URL`, parâmetros do banco, emissor e audiência do JWT, e origens autorizadas de desenvolvimento se habilitadas. A aplicação em perfil de produção falha na inicialização se configuração de segredo ou HTTPS público estiver ausente.
- No Compose, use `pg_isready` no Postgres e `depends_on` com `service_healthy` para a API. Flyway inicia e valida as migrações, e Hibernate valida o esquema. Liveness indica que o processo funciona. Readiness inclui banco e migrações completas. Exponha para monitoramento apenas os endpoints necessários de saúde do Actuator, sem detalhes públicos. Healthcheck da API usa utilitário efetivamente presente na imagem.
- Produção assume um host com proxy HTTPS terminando TLS, encaminhando host e protocolo ao serviço por loopback. Restrinja a confiança nos cabeçalhos encaminhados ao proxy. Use cookies seguros. Defina restart policy e shutdown gracioso. Banco fica na rede interna, sem porta pública.
- Registre logs com ID de correlação e erros de inicialização. Exclua cookies, tokens, senhas e links de categorias dos logs.
- Documente `docker compose up -d --build` para desenvolvimento e `docker compose -f compose.yaml -f compose.prod.yaml up -d --no-build` para produção. O guia inclui configuração e validação via `docker compose config --quiet`, deploy por imagem, verificação de readiness e consulta autenticada.
- Documente backup com `pg_dump` em formato custom e restauração com `pg_restore` em banco separado. Valide a restauração antes de trocar o banco ativo. Para atualização, gere backup, revise migrações, publique imagem e confirme readiness. Para rollback, use a imagem anterior apenas se for compatível com o esquema atual. Caso contrário, siga a restauração validada, indicando a janela de dados afetada.

## Aceitação

- **OPS-01** CI executa `./mvnw verify` com PostgreSQL real e constrói a imagem. Um banco novo sobe via Compose e readiness responde após a migração.
- **OPS-02** O smoke test cria carteira, abre conta e registra uma movimentação pela API. Recriar a API e reiniciar Postgres com o mesmo volume preserva os dados e restabelece readiness.
- **OPS-03** A configuração efetiva de produção mantém Postgres sem porta pública, cookies de autenticação com `Secure` e segredos fora da imagem. Um backup da base de smoke é restaurado em banco isolado e a movimentação continua consultável.
