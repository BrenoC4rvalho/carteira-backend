# Guia de integração do frontend

Este guia acompanha a [referência OpenAPI](openapi.yaml). A API ainda não expõe rotas de produto; cada rota e seu fluxo serão acrescentados no mesmo commit da implementação.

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

As sequências de autenticação, carteiras, orçamento, contas, movimentações, séries, cartões e visão mensal serão descritas quando as respectivas operações existirem no OpenAPI.
