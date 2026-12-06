# Spec 02 — Autenticação e carteiras

## Identidade e sessão

- Cadastro com e-mail único, normalizado, e senha armazenada via Spring Security `DelegatingPasswordEncoder` com BCrypt. Valide senha com 12 a 72 bytes UTF-8 para evitar truncamento. Login usa mensagem genérica para falha e possui limitação de tentativas por conta e origem. Configure limite também no proxy de produção.
- Use JWT assinado (RS256) de acesso com validade padrão de 15 minutos, contendo `sub`, `sid`, `iss`, `aud`, `iat` e `exp`. Valide assinatura, algoritmo, emissor, audiência, prazo e sessão ativa. Renove usando refresh token opaco aleatório, padrão 14 dias de validade absoluta da sessão, armazenado apenas como hash. Faça rotação serializada por sessão. Reuso de token rotacionado revoga a família e persiste a revogação antes do retorno 401. O cliente serializa chamadas de refresh.
- Entregue os dois tokens somente por cookies `HttpOnly`, `SameSite=Lax`, sem atributo `Domain`. Em produção, use `Secure` com HTTPS. Access com `Path=/api/v1`, refresh com `Path=/api/v1/auth`. Expire os cookies nos mesmos paths no logout. O JWT não carrega papéis de carteiras. Resolva a autorização com dados atuais em cada comando e consulta.
- Proteja todos os métodos mutáveis com CSRF, inclusive cadastro, login, refresh e logout. Exponha `GET /auth/csrf` sob o prefixo da API. Use `CookieCsrfTokenRepository` e a configuração SPA da versão do Spring Security com cookie de CSRF legível pelo frontend e header `X-XSRF-TOKEN`. Após login e logout, o cliente obtém um token CSRF novo. Documente o fluxo no OpenAPI. Promova frontend e API na mesma origem em produção. Em desenvolvimento, se habilitar CORS com credenciais, use allowlist de origens exatas.
- Rotas sob `/api/v1/auth`: `POST /register`, `POST /login`, `POST /refresh`, `POST /logout`, `GET /me`, `GET /csrf`. Refresh e logout podem operar via cookie de refresh quando o access vencer. Login, refresh e CSRF retornam `Cache-Control: no-store`.

## Carteiras e papéis

`wallet` armazena `owner_user_id` obrigatório. `wallet_member` associa demais usuários com unicidade por carteira e usuário. Um usuário pode ser dono em algumas carteiras e membro em outras. Adesão na versão inicial ocorre pelo dono adicionar o e-mail de um usuário já cadastrado. O dono não pode ser removido da carteira e transferir propriedade fica fora da primeira versão.

| Operação | Dono | Membro |
| --- | --- | --- |
| Ler dados, relatórios e alertas da carteira | Sim | Sim |
| Criar conta, atualizar seu nome e registrar transferência | Sim | Sim |
| Criar, editar e cancelar movimentações conforme estado, liquidar e gerir séries | Sim | Sim |
| Cadastrar e editar cartões, alocar compras e pagar faturas | Sim | Sim |
| Alterar dados da carteira, incluir ou remover membros, arquivar carteira, arquivar ou reativar conta | Sim | |
| Alterar percentuais, administrar categorias e subcategorias, emitir ou importar links de categorias | Sim | |

- Carteira arquivada permanece consultável pelos membros que ainda constam nela, e bloqueia operações financeiras, edição e compartilhamento. O arquivamento preserva histórico. Mostre arquivadas mediante filtro explícito.
- Rotas `POST/GET /api/v1/wallets`, `GET/PATCH/DELETE W`, `GET/POST W/members` e `DELETE W/members/{userId}`. `DELETE W` arquiva. A identidade do dono vem do usuário autenticado na criação. A política de acesso deve ser aplicada dentro da transação para comandos. Remover membro invalida o acesso à carteira nas requisições seguintes.
- A carteira nova nasce com configuração exata padrão de metas. A Spec 03 define o comportamento da configuração padrão sem exigir que `wallets` dependa de `budget`.

## Aceitação

- **AUTH-01** Login real emite cookies com atributos de produção. Sem CSRF, um POST falha. Access expira, refresh roda sem access válido, refresh repetido revoga a família e logout invalida a sessão.
- **AUTH-02** Alice é dona de A e membro de B. As quatro restrições solicitadas são verificadas em B (arquivar carteira, arquivar conta, alterar meta, criar categoria). O mesmo usuário executa uma operação permitida em B. Quem não pertence a B recebe 404.
- **AUTH-03** Remover membro bloqueia acesso mesmo com JWT válido. Carteira arquivada preserva extrato, histórico e membros autorizados para leitura.
