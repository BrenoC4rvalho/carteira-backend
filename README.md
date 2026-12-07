# Carteira backend

Backend de gestão financeira em Java 21. A implementação segue as [especificações](gestao-financeira-backend-specs/README.md); o estado das tarefas está em [PROGRESSO.md](PROGRESSO.md).

Contratos de integração: [OpenAPI 3.1](docs/api/openapi.yaml) e [guia do frontend](docs/api/guia-frontend.md).

## Desenvolvimento

Execute `./mvnw verify` para rodar os testes. Os testes de integração usam PostgreSQL 17 via Testcontainers e exigem acesso ao Docker.

Para subir um banco novo e a API localmente:

```bash
docker compose config --quiet
docker compose up -d --build
curl -fsS http://127.0.0.1:8080/actuator/health/readiness
```

O Compose mantém os dados no volume nomeado `postgres_data`, não publica a porta do PostgreSQL e usa a senha *somente de desenvolvimento* em `docker/dev-postgres-password.txt`. Não use esse arquivo em produção. O `./mvnw verify` inclui Checkstyle, testes unitários, testes de integração com Postgres real, verificação modular e o teste de cobertura das rotas pelo [OpenAPI](docs/api/openapi.yaml). O [guia do frontend](docs/api/guia-frontend.md) contém autenticação, CSRF, chamadas TypeScript, respostas e erros. Não há CORS aberto por padrão; em desenvolvimento use frontend no mesmo domínio/proxy, ou configure uma origem específica antes de expor a API.

Depois de `docker build -t carteira-api:local .`, rode `bash docker/smoke.sh` para testar em um projeto Compose temporário: readiness, cadastro/login, carteira, conta, movimentação, recriação da API, reinício do banco com o mesmo volume e restauração de dump em banco isolado. O script remove somente o projeto e o volume temporários que criou; não usa o volume do seu Compose de desenvolvimento.

## Produção

Use uma imagem publicada e identificada por tag imutável ou digest. O pipeline constrói e testa a imagem localmente; a publicação no registry depende das credenciais e do endereço do projeto. A API espera um proxy HTTPS no mesmo host, encaminhando para `127.0.0.1:8080`. O serviço não confia em `Forwarded`/`X-Forwarded-*` por padrão; não permita acesso externo direto à porta HTTP. O PostgreSQL não tem porta publicada. Os cookies de autenticação são `Secure` no perfil `prod`.

Crie `.env` a partir de [.env.example](.env.example), preenchendo `APP_IMAGE`, `APP_PUBLIC_BASE_URL` (HTTPS), `APP_PORT`, `APP_JWT_ISSUER`, `APP_JWT_AUDIENCE`, `DB_PASSWORD_FILE` e `JWT_PRIVATE_KEY_FILE`. Os caminhos dos dois últimos apontam a arquivos no host, fora do repositório e da imagem. `POSTGRES_DB=carteira`, `POSTGRES_USER=carteira` e a URL JDBC interna `jdbc:postgresql://postgres:5432/carteira` estão definidos no Compose. Não coloque a senha ou a chave no `.env` nem em argumentos de processo. A aplicação falha na inicialização se faltar chave RSA PKCS#8 legível, emissor, audiência, URL pública HTTPS ou cookies seguros.

Gere a chave fora do repositório e restrinja leitura ao UID/GID 10001 da API. Por exemplo, no host:

```bash
sudo install -d -m 0700 /srv/carteira/secrets
sudo openssl rand -hex -out /srv/carteira/secrets/db_password 32
sudo openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 \
  -out /srv/carteira/secrets/jwt_private_key.pem
sudo chgrp 10001 /srv/carteira/secrets/db_password /srv/carteira/secrets/jwt_private_key.pem
sudo chmod 0440 /srv/carteira/secrets/db_password /srv/carteira/secrets/jwt_private_key.pem
docker compose -f compose.yaml -f compose.prod.yaml config --quiet
docker compose -f compose.yaml -f compose.prod.yaml up -d --no-build
curl -fsS http://127.0.0.1:8080/actuator/health/readiness
```

Valide os direitos de leitura dos secrets no host e nos contêineres antes de abrir tráfego. Para trocar a chave JWT, instale o novo arquivo no host, reinicie a API e planeje a invalidação dos access tokens existentes; refresh tokens continuam no banco. Para rotação da senha do banco, altere-a no PostgreSQL e no arquivo em uma janela coordenada. Apenas o endpoint `health` do Actuator é público, sem detalhes; `liveness` confirma o processo e `readiness` inclui o banco após as migrações Flyway e a validação Hibernate. Os logs de erro de inicialização aparecem em `docker compose logs api`; cada resposta/log recebe `X-Correlation-ID` para rastreio. Não copie cookies, tokens, senhas ou links de exportação para tickets ou logs.

Uma consulta autenticada deve iniciar com `GET /api/v1/auth/csrf`, `POST /api/v1/auth/login` usando `X-XSRF-TOKEN` e depois `GET /api/v1/auth/me` com o cookie `ACCESS_TOKEN`. Veja os exemplos completos no guia do frontend.

## Backup, atualização e rollback

Faça backup *antes* de atualizar a imagem ou aplicar novas migrações. Um dump custom pode ser criado sem publicar a porta do banco:

```bash
docker compose -f compose.yaml -f compose.prod.yaml exec -T postgres \
  pg_dump -U carteira -d carteira -Fc > carteira-$(date +%Y%m%d-%H%M%S).dump
```

Teste a restauração em um banco separado, sem apontar a API de produção para ele. Depois de conferir a contagem e consultar uma movimentação conhecida, retenha o dump conforme sua política:

```bash
docker compose -f compose.yaml -f compose.prod.yaml exec -T postgres \
  createdb -U carteira carteira_restore
docker compose -f compose.yaml -f compose.prod.yaml exec -T postgres \
  pg_restore -U carteira -d carteira_restore --no-owner < backup-validado.dump
docker compose -f compose.yaml -f compose.prod.yaml exec -T postgres \
  psql -U carteira -d carteira_restore -c 'select count(*) from cash_transaction;'
```

Para atualizar: registre a tag/digest anterior, gere e valide o backup, revise as migrações, altere `APP_IMAGE`, execute `docker compose -f compose.yaml -f compose.prod.yaml up -d --no-build`, confirme readiness e teste login/consulta. Para rollback, volte à imagem anterior **somente** se ela aceitar o esquema atual. Flyway não desfaz automaticamente migrações; se o esquema mudou de forma incompatível, restaure o backup validado em um banco separado, planeje a troca e informe a janela de dados posteriores ao dump que será perdida ou exigirá reconciliação. Não rode `down -v` em produção.
