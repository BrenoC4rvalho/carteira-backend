# Guia de integração do frontend

Este guia acompanha a [referência OpenAPI](openapi.yaml). As operações disponíveis agora são `getCsrfToken`, `registerUser`, `loginUser` e `getCurrentUser`.

## Convenções do contrato

- Prefixo: `/api/v1`. Configure a URL base para a mesma origem do frontend em produção.
- Os cookies de autenticação serão gerenciados pelo navegador. Toda chamada autenticada usará `credentials: 'include'`.
- Escritas usarão `X-XSRF-TOKEN`, obtido pela rota de CSRF da Spec 02. Após login e logout, o cliente buscará o token novamente.
- Dinheiro e percentuais são strings decimais, por exemplo `"120.00"` e `"25.00"`. Datas financeiras são `YYYY-MM-DD`; meses são `YYYY-MM`.
- Recursos mutáveis devolvem `ETag: "0"`, `"1"` etc. Envie o valor recebido em `If-Match` ao alterar ou excluir o recurso; uma versão desatualizada gera `409 VERSION_CONFLICT`.
- Comandos financeiros `POST` exigem `Idempotency-Key`. Reenvie a mesma chave com a mesma carga se o resultado for incerto; outra carga com a mesma chave gera `409 IDEMPOTENCY_KEY_CONFLICT`.
- Erros usam `application/problem+json` e um campo `code` estável.

```ts
const apiBase = new URL('/api/v1/', window.location.origin);

async function apiFetch(path: string, init: RequestInit = {}): Promise<Response> {
  return fetch(new URL(path.replace(/^\//, ''), apiBase), {
    ...init,
    credentials: 'include',
  });
}
```

## Cadastro

`getCsrfToken` é público e retorna o cookie `XSRF-TOKEN` e o mesmo valor no JSON. Envie esse valor no cabeçalho `X-XSRF-TOKEN` ao chamar `registerUser`. O cadastro devolve `201` com `id` e e-mail normalizado; ele ainda não autentica o navegador. Falha de CSRF retorna `403 CSRF_INVALID`, senha fora de 12–72 bytes retorna `400 INVALID_PASSWORD`, e e-mail repetido retorna `409 EMAIL_ALREADY_REGISTERED`.

```ts
const csrfResponse = await apiFetch('auth/csrf');
const { token } = await csrfResponse.json() as { token: string };

const registration = await apiFetch('auth/register', {
  method: 'POST',
  headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': token },
  body: JSON.stringify({ email: 'ana@example.test', password: 'senha-ficticia-longa' }),
});
if (!registration.ok) throw await registration.json();
const user = await registration.json() as { id: string; email: string };
```

## Login e usuário atual

`loginUser` exige CSRF e retorna os cookies `ACCESS_TOKEN` (15 minutos) e `REFRESH_TOKEN` (14 dias). Ambos são `HttpOnly`, `SameSite=Lax` e não devem ser lidos nem persistidos pelo frontend. Em produção, terão `Secure`. Após login, chame `getCsrfToken` novamente antes de outra escrita. `getCurrentUser` usa o cookie de acesso e retorna `401 UNAUTHENTICATED` se ele faltar, expirar ou a sessão for revogada. Login inválido usa sempre `401 INVALID_CREDENTIALS`.

```ts
const loginCsrf = await apiFetch('auth/csrf').then(async response =>
  (await response.json() as { token: string }).token);
const login = await apiFetch('auth/login', {
  method: 'POST',
  headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': loginCsrf },
  body: JSON.stringify({ email: 'ana@example.test', password: 'senha-ficticia-longa' }),
});
if (!login.ok) throw await login.json();
const currentUser = await apiFetch('auth/me').then(async response => {
  if (!response.ok) throw await response.json();
  return response.json() as Promise<{ id: string; email: string }>;
});
const nextCsrf = await apiFetch('auth/csrf').then(async response =>
  (await response.json() as { token: string }).token);
```

Os fluxos de refresh, logout, carteiras, orçamento, contas, movimentações, séries, cartões e visão mensal serão descritos quando suas operações existirem no OpenAPI.
