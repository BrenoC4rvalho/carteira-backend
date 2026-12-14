# Guia de integração do frontend

Este guia acompanha a [referência OpenAPI](openapi.yaml) de autenticação, carteiras, metas, contas, movimentações, séries, cartões e visão mensal.

Na resposta de `confirmRecurringOccurrences`, cada item inclui `state: "CONFIRMED"`, a identidade da série e o `resultId` da movimentação ou compra criada. `count` e `totalAmount` resumem a seleção confirmada.
`listRecurringOccurrences` apresenta desde a primeira ocorrência prevista, sem confirmar pagamentos ou compras. Cada item inclui meta, categoria, intervalo efetivo e conta sugerida ou cartão; alterações e materializações preservam a identidade `seriesId` e `occurrenceIndex`.
Uma recorrência de caixa com baixa parcial permanece `TO_CONFIRM`; a confirmação liquida somente o saldo restante, informado no total retornado.

## Convenções do contrato

- Prefixo: `/api/v1`. Configure a URL base para a mesma origem do frontend em produção.
- Os cookies de autenticação serão gerenciados pelo navegador. Toda chamada autenticada usará `credentials: 'include'`.
- Escritas usam `X-XSRF-TOKEN` com o valor do cookie legível `XSRF-TOKEN`. Chame `getCsrfToken` para receber o cookie; a resposta é `204` sem corpo. Após login e logout, busque o token novamente.
- Dinheiro e percentuais são strings decimais, por exemplo `"120.00"` e `"25.00"`. Datas financeiras são `YYYY-MM-DD`; meses são `YYYY-MM`.
- Recursos mutáveis devolvem `ETag: "0"`, `"1"` etc. Envie o valor recebido em `If-Match` ao alterar ou excluir o recurso; uma versão desatualizada gera `409 VERSION_CONFLICT`.
- Comandos financeiros `POST` exigem `Idempotency-Key`. Reenvie a mesma chave com a mesma carga se o resultado for incerto; outra carga com a mesma chave gera `409 IDEMPOTENCY_KEY_CONFLICT`.
- Erros usam `application/problem+json` e um campo `code` estável.
- Toda resposta inclui `X-Correlation-ID` (UUID). O frontend pode enviar um UUID nesse cabeçalho para rastrear uma chamada; valores inválidos são substituídos. Guarde o ID ao relatar erro, mas nunca registre cookies, tokens, senhas ou links de exportação.

```ts
const apiBase = new URL('/api/v1/', window.location.origin);

async function apiFetch(path: string, init: RequestInit = {}): Promise<Response> {
  return fetch(new URL(path.replace(/^\//, ''), apiBase), {
    ...init,
    credentials: 'include',
  });
}

function readCookie(name: string): string | undefined {
  return document.cookie.split('; ')
    .find(part => part.startsWith(`${name}=`))
    ?.slice(name.length + 1);
}

async function getCsrf(): Promise<string> {
  const response = await apiFetch('auth/csrf');
  if (response.status !== 204) throw await response.json();
  const token = readCookie('XSRF-TOKEN');
  if (!token) throw new Error('Cookie XSRF-TOKEN ausente');
  return decodeURIComponent(token);
}
```

## Cadastro

`getCsrfToken` é público e define o cookie `XSRF-TOKEN`. Envie seu valor no cabeçalho `X-XSRF-TOKEN` ao chamar `registerUser`. O cadastro devolve `201` com `id`, nome e e-mail normalizado; ele ainda não autentica o navegador. Falha de CSRF retorna `403 CSRF_INVALID`, senha fora de 12–72 bytes retorna `400 INVALID_PASSWORD`, e e-mail repetido retorna `409 EMAIL_ALREADY_REGISTERED`.

```ts
const token = await getCsrf();

const registration = await apiFetch('auth/register', {
  method: 'POST',
  headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': token },
  body: JSON.stringify({ name: 'Ana', email: 'ana@example.test', password: 'senha-ficticia-longa' }),
});
if (!registration.ok) throw await registration.json();
const user = await registration.json() as { id: string; name: string | null; email: string };
```

## Login e usuário atual

`loginUser` exige CSRF e retorna os cookies `ACCESS_TOKEN` (15 minutos) e `REFRESH_TOKEN` (14 dias). Ambos são `HttpOnly`, `SameSite=Lax` e não devem ser lidos nem persistidos pelo frontend. Em produção, terão `Secure`. Após login, chame `getCsrfToken` novamente antes de outra escrita. `getCurrentUser` usa o cookie de acesso e retorna `401 UNAUTHENTICATED` se ele faltar, expirar ou a sessão for revogada. Login inválido usa sempre `401 INVALID_CREDENTIALS`.

```ts
const loginCsrf = await getCsrf();
const login = await apiFetch('auth/login', {
  method: 'POST',
  headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': loginCsrf },
  body: JSON.stringify({ email: 'ana@example.test', password: 'senha-ficticia-longa' }),
});
if (!login.ok) throw await login.json();
const currentUser = await apiFetch('auth/me').then(async response => {
  if (!response.ok) throw await response.json();
  return response.json() as Promise<{ id: string; name: string | null; email: string }>;
});
const nextCsrf = await getCsrf();
```

Cinco falhas de senha para a mesma conta e origem em 15 minutos levam a `429 LOGIN_RATE_LIMITED` nas próximas tentativas. O proxy de produção também limitará tentativas por origem.

## Edição de perfil e senha

`PATCH auth/me` recebe `name` e/ou `email`, exige autenticação e CSRF e retorna o perfil atualizado. O nome é aparado e deve ser não vazio; contas antigas podem ter nome nulo até a primeira edição. O e-mail é normalizado e passa a valer no login; duplicidade retorna `409 EMAIL_ALREADY_REGISTERED`. `PATCH auth/me/password` recebe `currentPassword` e `newPassword`, exige autenticação e CSRF e retorna `204`; a senha nova segue a política do cadastro. Após o sucesso todas as sessões são revogadas e é necessário novo login. Senha atual incorreta retorna `401 INVALID_CREDENTIALS`.

## Renovação e saída

`refreshSession` usa o cookie HttpOnly de refresh mesmo quando o access expirou. Envie CSRF; o servidor rotaciona o refresh e devolve cookies novos. Faça apenas uma chamada de refresh por vez quando várias chamadas retornarem 401: chamadas simultâneas com o refresh antigo seriam interpretadas como reuso e revogariam a sessão. Se refresh retornar `401 INVALID_REFRESH` ou `401 REFRESH_REUSED`, encaminhe o usuário ao login. `logoutSession` devolve `204` sem corpo, expira os cookies nos caminhos originais e invalida o access imediatamente.

```ts
let refreshInFlight: Promise<void> | undefined;

async function refreshOnce(): Promise<void> {
  refreshInFlight ??= (async () => {
    const csrf = await getCsrf();
    const response = await apiFetch('auth/refresh', {
      method: 'POST', headers: { 'X-XSRF-TOKEN': csrf },
    });
    if (!response.ok) throw await response.json();
  })().finally(() => { refreshInFlight = undefined; });
  return refreshInFlight;
}

async function authenticatedFetch(path: string, init: RequestInit = {}): Promise<Response> {
  let response = await apiFetch(path, init);
  if (response.status !== 401) return response;
  await refreshOnce();
  response = await apiFetch(path, init);
  return response;
}

const csrfForLogout = await getCsrf();
const logout = await apiFetch('auth/logout', {
  method: 'POST', headers: { 'X-XSRF-TOKEN': csrfForLogout },
});
if (logout.status !== 204) throw await logout.json();
```

## Criar e consultar carteiras

Após login e um novo `getCsrfToken`, chame `createWallet`. O dono vem da sessão; o fuso IANA é fixo na criação e, se omitido, usa `America/Sao_Paulo`. Use o `id` retornado em `getWallet` e nas rotas subsequentes. `listWallets` devolve `items`, `total`, `page` e `size`, ordenados por ID; o padrão oculta carteiras arquivadas. `getWallet` retorna `404 WALLET_NOT_FOUND` tanto para ID ausente quanto para carteira de outra pessoa.

```ts
const walletCsrf = await getCsrf();
const createdWalletResponse = await authenticatedFetch('wallets', {
  method: 'POST',
  headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': walletCsrf },
  body: JSON.stringify({ name: 'Casa', zoneId: 'America/Sao_Paulo' }),
});
if (createdWalletResponse.status !== 201) throw await createdWalletResponse.json();
const wallet = await createdWalletResponse.json() as { id: string; version: number };
const walletId = wallet.id;
const walletPage = await authenticatedFetch('wallets?page=0&size=20');
const walletDetail = await authenticatedFetch(`wallets/${walletId}`);
```

## Incluir membros

O dono chama `addWalletMember` com o e-mail de alguém já cadastrado e o ETag atual de `getWallet` em `If-Match`. O retorno `201` traz `userId`; a versão da carteira aumenta. `listWalletMembers` lista dono e participantes com nome, e-mail e papel (`OWNER` ou `MEMBER`). Nome pode ser nulo para contas antigas; use o e-mail como rótulo. Membros podem consultar a carteira, mas recebem `403 OWNER_REQUIRED` ao tentar administrar outros membros. Quem não pertence à carteira recebe `404 WALLET_NOT_FOUND`. Uma versão desatualizada retorna `409 VERSION_CONFLICT`; busque a carteira novamente antes de decidir se deve repetir a alteração.

```ts
const currentWallet = await authenticatedFetch(`wallets/${walletId}`);
const etag = currentWallet.headers.get('ETag');
if (!etag) throw new Error('ETag ausente');
const memberCsrf = await getCsrf();
const addedMember = await authenticatedFetch(`wallets/${walletId}/members`, {
  method: 'POST',
  headers: {
    'Content-Type': 'application/json',
    'X-XSRF-TOKEN': memberCsrf,
    'If-Match': etag,
  },
  body: JSON.stringify({ email: 'beatriz@example.test' }),
});
if (addedMember.status !== 201) throw await addedMember.json();
const member = await addedMember.json() as { userId: string; email: string };
const memberPage = await authenticatedFetch(`wallets/${walletId}/members?page=0&size=20`);
```

## Alterar, remover membro e arquivar

`renameWallet`, `removeWalletMember` e `archiveWallet` exigem dono, CSRF e o ETag atual em `If-Match`. Após cada alteração, busque o ETag novo com `getWallet` antes da próxima. Remover um membro bloqueia suas próximas chamadas mesmo que seu JWT continue válido; o dono não pode ser removido. Arquivar oculta a carteira de `listWallets` por padrão, mas dono e membros restantes ainda podem ler seu histórico com `getWallet` e `includeArchived=true`. Alterações em carteira arquivada retornam `409 WALLET_ARCHIVED`. Os dois DELETE retornam `204` sem corpo.

```ts
const etagForRename = (await authenticatedFetch(`wallets/${walletId}`)).headers.get('ETag');
if (!etagForRename) throw new Error('ETag ausente');
const renamedWallet = await authenticatedFetch(`wallets/${walletId}`, {
  method: 'PATCH',
  headers: {
    'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
    'If-Match': etagForRename,
  },
  body: JSON.stringify({ name: 'Casa atualizada' }),
});
if (!renamedWallet.ok) throw await renamedWallet.json();

const currentEtag = (await authenticatedFetch(`wallets/${walletId}`)).headers.get('ETag');
if (!currentEtag) throw new Error('ETag ausente');
const removed = await authenticatedFetch(`wallets/${walletId}/members/${member.userId}`, {
  method: 'DELETE',
  headers: { 'X-XSRF-TOKEN': await getCsrf(), 'If-Match': currentEtag },
});
if (removed.status !== 204) throw await removed.json();

const archiveEtag = (await authenticatedFetch(`wallets/${walletId}`)).headers.get('ETag');
if (!archiveEtag) throw new Error('ETag ausente');
const archived = await authenticatedFetch(`wallets/${walletId}`, {
  method: 'DELETE',
  headers: { 'X-XSRF-TOKEN': await getCsrf(), 'If-Match': archiveEtag },
});
if (archived.status !== 204) throw await archived.json();
```

## Metas da carteira

`getBudgetTargets` exige autenticação e participação na carteira; sem distribuição gravada, retorna os seis códigos com `FINANCIAL_FREEDOM=100.00`, demais `0.00`, versão 0 e ETag `"0"`. `replaceBudgetTargets` exige dono, CSRF e `If-Match` atual. Envie os seis códigos exatamente uma vez, cada percentual entre 0 e 100 com no máximo duas casas, somando exatamente 100.00. A troca é atômica e incrementa a versão; gasto poderá exceder a meta. Os percentuais são strings decimais. Respostas: `200`; `400 INVALID_TARGETS` ou `INVALID_VERSION`; `401 UNAUTHENTICATED`; `403 OWNER_REQUIRED` ou `CSRF_INVALID`; `404 WALLET_NOT_FOUND`; `409 VERSION_CONFLICT` ou `WALLET_ARCHIVED`.

```ts
type TargetCode = 'FIXED_COSTS' | 'COMFORT' | 'GOALS' | 'PLEASURES'
  | 'KNOWLEDGE' | 'FINANCIAL_FREEDOM';
type Target = { code: TargetCode; percentage: string };
type Distribution = { targets: Target[]; version: number };

const targetRoute = `wallets/${walletId}/budget/targets`;
const currentTargets = await authenticatedFetch(targetRoute);
if (!currentTargets.ok) throw await currentTargets.json();
const etag = currentTargets.headers.get('ETag');
if (!etag) throw new Error('ETag ausente');
const currentDistribution = await currentTargets.json() as Distribution;
const replacement: Target[] = [
  { code: 'FIXED_COSTS', percentage: '0.00' },
  { code: 'COMFORT', percentage: '20.00' },
  { code: 'GOALS', percentage: '0.00' },
  { code: 'PLEASURES', percentage: '0.00' },
  { code: 'KNOWLEDGE', percentage: '0.00' },
  { code: 'FINANCIAL_FREEDOM', percentage: '80.00' },
];
const savedTargets = await authenticatedFetch(targetRoute, {
  method: 'PUT',
  headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
    'If-Match': etag },
  body: JSON.stringify({ targets: replacement }),
});
if (!savedTargets.ok) throw await savedTargets.json();
const newDistribution = await savedTargets.json() as Distribution;
```

## Categorias

`listCategories` exige participação na carteira e aceita `includeArchived=false`, `page=0` e `size=20` (1–100); retorna `{ items, total, page, size }`. `createCategory` exige dono e CSRF; `name` tem 1–100 caracteres após trim, normalização NFC e unicidade sem distinguir maiúsculas/minúsculas dentro da carteira. A resposta é `201` com categoria, versão 0 e ETag `"0"`. `Café`, `CAFÉ` e a grafia com acento decomposto são a mesma chave, mas a grafia normalizada é preservada na exibição. Erros: `400 INVALID_PAGE` ou `INVALID_CATEGORY_NAME`, `401 UNAUTHENTICATED`, `403 OWNER_REQUIRED`/`CSRF_INVALID`, `404 WALLET_NOT_FOUND`, `409 CATEGORY_EXISTS`/`WALLET_ARCHIVED`.

```ts
type Category = { id: string; walletId: string; name: string; archived: boolean; version: number };
type CategoryPage = { items: Category[]; total: number; page: number; size: number };

const createdCategory = await authenticatedFetch(`wallets/${walletId}/categories`, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf() },
  body: JSON.stringify({ name: 'Café' }),
});
if (createdCategory.status !== 201) throw await createdCategory.json();
const category = await createdCategory.json() as Category;
const categoriesResponse = await authenticatedFetch(
  `wallets/${walletId}/categories?includeArchived=false&page=0&size=20`);
if (!categoriesResponse.ok) throw await categoriesResponse.json();
const categories = await categoriesResponse.json() as CategoryPage;
```

`renameCategory` e `archiveCategory` exigem dono, CSRF e a versão atual da própria categoria em `If-Match`; a versão da carteira não serve. Renomear retorna `200`, categoria atualizada e novo ETag. Arquivar retorna `204`, mantém referências históricas e retira a categoria da listagem padrão; `includeArchived=true` a mostra. Após o arquivo, outra alteração retorna `409 CATEGORY_ARCHIVED`. Outros erros: `400 INVALID_CATEGORY_NAME`/`INVALID_VERSION`, `401 UNAUTHENTICATED`, `403 OWNER_REQUIRED`/`CSRF_INVALID`, `404 CATEGORY_NOT_FOUND`/`WALLET_NOT_FOUND`, `409 CATEGORY_EXISTS`/`VERSION_CONFLICT`/`WALLET_ARCHIVED`.

```ts
const categoryRoute = `wallets/${walletId}/categories/${category.id}`;
const renamedCategory = await authenticatedFetch(categoryRoute, {
  method: 'PATCH',
  headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
    'If-Match': createdCategory.headers.get('ETag') ?? '"0"' },
  body: JSON.stringify({ name: 'Feira' }),
});
if (!renamedCategory.ok) throw await renamedCategory.json();
const renamedEtag = renamedCategory.headers.get('ETag');
if (!renamedEtag) throw new Error('ETag ausente');
const archivedCategory = await authenticatedFetch(categoryRoute, {
  method: 'DELETE',
  headers: { 'X-XSRF-TOKEN': await getCsrf(), 'If-Match': renamedEtag },
});
if (archivedCategory.status !== 204) throw await archivedCategory.json();
```

## Migração para categoria única

A Spec 11 remove as rotas de subcategoria e o campo `subcategoryId` de requisições e respostas. Interrompa escritas durante a atualização coordenada: valide os vínculos existentes, aplique as migrações e atualize o frontend para enviar apenas `categoryId` antes de retomar. Se houver vínculo sem categoria pai confiável, a migração aborta e o banco anterior permanece preservado. Links antigos continuam importando somente as categorias principais; nomes históricos de subcategoria permanecem na auditoria.

## Link de categorias

`createCategoryExport` exige dono da origem e CSRF. Envie IDs únicos de categorias ativas; `expiresInDays` vale 7 por padrão e aceita 1–30. A resposta `201` traz `id`, `sourceWalletId`, token aleatório de 256 bits e `expiresAt`; o servidor guarda apenas o hash do token e um snapshot dos nomes das categorias ativas. O token só aparece nessa resposta: preserve-o no cliente apenas pelo tempo necessário para compartilhar. O link do frontend pode colocá-lo no fragmento (`#token=...`), nunca na query da API. Alterar nomes na origem depois da emissão não muda o snapshot. `revokeCategoryExport` exige dono e CSRF, retorna `204` sem corpo e impede futuras importações, sem afetar cópias já concluídas. Erros: `400 INVALID_EXPORT`, `401 UNAUTHENTICATED`, `403 OWNER_REQUIRED`/`CSRF_INVALID`, `404 WALLET_NOT_FOUND`/`EXPORT_NOT_FOUND`, `409 WALLET_ARCHIVED`, `422 CATEGORY_UNAVAILABLE`.

```ts
const exportResponse = await authenticatedFetch(`wallets/${walletId}/category-exports`, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf() },
  body: JSON.stringify({ categoryIds: [category.id], expiresInDays: 7 }),
});
if (exportResponse.status !== 201) throw await exportResponse.json();
const categoryExport = await exportResponse.json() as {
  id: string; sourceWalletId: string; token: string; expiresAt: string;
};
const shareUrl = new URL('/importar-categorias', window.location.origin);
shareUrl.hash = new URLSearchParams({ token: categoryExport.token }).toString();

const revokeResponse = await authenticatedFetch(
  `wallets/${walletId}/category-exports/${categoryExport.id}`, {
    method: 'DELETE', headers: { 'X-XSRF-TOKEN': await getCsrf() },
  });
if (revokeResponse.status !== 204) throw await revokeResponse.json();
```

`importCategories` exige ser dono da carteira de destino, CSRF, `Idempotency-Key` e o token recebido no corpo, nunca na URL da API. O dono da origem não precisa participar do destino e o importador não ganha acesso à origem. A importação copia apenas os nomes das categorias principais do snapshot, em uma transação; links antigos continuam válidos e suas subcategorias aninhadas são ignoradas. Cria UUIDs novos onde faltar nome normalizado e retorna `{ created, ignored }`, com status `created`, `existing` ou `archived`. Repetir com a mesma chave e token devolve a resposta original; outra chave faz uma nova tentativa sem duplicar nomes. Uma carga diferente na mesma chave retorna `409 IDEMPOTENCY_KEY_CONFLICT`. O mesmo link serve para outras carteiras. Destino igual à origem retorna `409 SAME_WALLET_IMPORT`. Token inválido, vencido ou revogado, ou origem arquivada, retorna `410 EXPORT_UNAVAILABLE` sem criar categorias. Outros erros: `400 INVALID_EXPORT_TOKEN`/`IDEMPOTENCY_KEY_REQUIRED`, `401 UNAUTHENTICATED`, `403 OWNER_REQUIRED`/`CSRF_INVALID`, `404 WALLET_NOT_FOUND`, `409 WALLET_ARCHIVED`.

```ts
const destinationWalletId = '61100000-0000-4000-8000-000000000001'; // ID retornado por createWallet
const receivedToken = new URLSearchParams(window.location.hash.slice(1)).get('token');
if (!receivedToken) throw new Error('Token do link ausente');
const importResponse = await authenticatedFetch(
  `wallets/${destinationWalletId}/category-imports`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'Idempotency-Key': crypto.randomUUID() },
    body: JSON.stringify({ token: receivedToken }),
  });
if (!importResponse.ok) throw await importResponse.json();
const imported = await importResponse.json() as {
  created: { id: string; name: string; status: 'created' }[];
  ignored: { id: string; name: string; status: 'existing' | 'archived' }[];
};
```

## Contas bancárias e diário

`createBankAccount` pode ser chamado por dono ou membro da carteira ativa, com CSRF e `Idempotency-Key`. Envie `name` (1–100 caracteres após trim), `openingBalance` como string decimal com sinal (padrão `"0.00"`), `openingDate` em `YYYY-MM-DD` (padrão: hoje no fuso da carteira; não pode ser futura) e `confirmOpening: true`. A abertura cria um lançamento `OPENING` no diário na mesma transação, mas não conta como receita. Repetir a mesma chave e carga devolve exatamente a conta original; outra carga na mesma chave retorna `409 IDEMPOTENCY_KEY_CONFLICT`. `listBankAccounts` aceita `includeArchived=false`, `page=0` e `size=20` (1–100), retorna `{ items, total, page, size, walletBalance }`; o total da carteira inclui todas as contas, independentemente dos filtros da lista. `currentBalance` soma efeitos até hoje local e `negativeBalance` indica saldo negativo. Erros: `400 INVALID_ACCOUNT_NAME`/`INVALID_AMOUNT`/`INVALID_OPENING_DATE`/`OPENING_NOT_CONFIRMED`/`INVALID_PAGE`/`IDEMPOTENCY_KEY_REQUIRED`, `401 UNAUTHENTICATED`, `403 CSRF_INVALID`, `404 WALLET_NOT_FOUND`, `409 WALLET_ARCHIVED`.

```ts
type BankAccount = { id: string; walletId: string; name: string; status: 'ACTIVE' | 'ARCHIVED';
  openingBalance: string; openingDate: string; currentBalance: string;
  negativeBalance: boolean; version: number };
type BankAccountPage = { items: BankAccount[]; total: number; page: number;
  size: number; walletBalance: string };

const opened = await authenticatedFetch(`wallets/${walletId}/bank-accounts`, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
    'Idempotency-Key': crypto.randomUUID() },
  body: JSON.stringify({ name: 'Banco A', openingBalance: '1000.00',
    confirmOpening: true }),
});
if (opened.status !== 201) throw await opened.json();
const account = await opened.json() as BankAccount;
const accountList = await authenticatedFetch(
  `wallets/${walletId}/bank-accounts?includeArchived=false&page=0&size=20`);
if (!accountList.ok) throw await accountList.json();
const accountPage = await accountList.json() as BankAccountPage;
```

`getBankAccount` exige participação na carteira e retorna `200`, dados da conta e ETag mesmo após arquivamento. `listBankEntries` exige a mesma permissão e aceita `from`/`to` em `YYYY-MM-DD`, `page=0`, `size=20` (1–100); devolve `{ items, total, page, size }`. Cada entrada informa `entryType`, `delta` com sinal, `effectiveDate`, referência única e ator. Filtros do extrato não mudam `walletBalance` de `listBankAccounts`. Erros: `400 INVALID_ENTRY_FILTER`, `401 UNAUTHENTICATED`, `404 ACCOUNT_NOT_FOUND`/`WALLET_NOT_FOUND`.

```ts
type BankEntry = { id: string; accountId: string; entryType: string; delta: string;
  effectiveDate: string; referenceType: string; referenceId: string; actorUserId: string };
type BankEntryPage = { items: BankEntry[]; total: number; page: number; size: number };
const accountDetail = await authenticatedFetch(
  `wallets/${walletId}/bank-accounts/${account.id}`);
if (!accountDetail.ok) throw await accountDetail.json();
const accountEtag = accountDetail.headers.get('ETag');
const entriesResponse = await authenticatedFetch(
  `wallets/${walletId}/bank-accounts/${account.id}/entries?from=2026-12-01&to=2026-12-31&page=0&size=20`);
if (!entriesResponse.ok) throw await entriesResponse.json();
const entries = await entriesResponse.json() as BankEntryPage;
```

`renameBankAccount` pode ser chamado por dono ou membro, exige CSRF e o ETag atual da conta em `If-Match`, e altera apenas `name`; saldo e data de abertura permanecem fixos. Retorna `200`, conta atualizada e novo ETag. Erros: `400 INVALID_ACCOUNT_NAME`/`INVALID_VERSION`, `401 UNAUTHENTICATED`, `403 CSRF_INVALID`, `404 ACCOUNT_NOT_FOUND`/`WALLET_NOT_FOUND`, `409 VERSION_CONFLICT`/`ACCOUNT_ARCHIVED`/`WALLET_ARCHIVED`.

```ts
if (!accountEtag) throw new Error('ETag ausente');
const renamedAccount = await authenticatedFetch(
  `wallets/${walletId}/bank-accounts/${account.id}`, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'If-Match': accountEtag },
    body: JSON.stringify({ name: 'Banco renomeado' }),
  });
if (!renamedAccount.ok) throw await renamedAccount.json();
```

`archiveBankAccount` e `reactivateBankAccount` exigem dono, CSRF e o ETag atual da conta em `If-Match`. O arquivo é lógico, só aceita saldo atual exatamente zero, devolve `204` sem corpo e mantém `getBankAccount`/`listBankEntries` acessíveis. A conta arquivada sai da lista padrão, mas aparece com `includeArchived=true`; não pode receber novos efeitos bancários. Reativar retorna `200`, conta `ACTIVE` e novo ETag. Erros: `400 INVALID_VERSION`, `401 UNAUTHENTICATED`, `403 OWNER_REQUIRED`/`CSRF_INVALID`, `404 ACCOUNT_NOT_FOUND`/`WALLET_NOT_FOUND`, `409 ACCOUNT_BALANCE_NOT_ZERO`/`ACCOUNT_ARCHIVED`/`ACCOUNT_ACTIVE`/`VERSION_CONFLICT`/`WALLET_ARCHIVED`.

```ts
const emptyAccountId = '62200000-0000-4000-8000-000000000001'; // conta com saldo zero
const emptyDetail = await authenticatedFetch(
  `wallets/${walletId}/bank-accounts/${emptyAccountId}`);
if (!emptyDetail.ok) throw await emptyDetail.json();
const emptyEtag = emptyDetail.headers.get('ETag');
if (!emptyEtag) throw new Error('ETag ausente');
const archiveResponse = await authenticatedFetch(
  `wallets/${walletId}/bank-accounts/${emptyAccountId}`, {
    method: 'DELETE',
    headers: { 'X-XSRF-TOKEN': await getCsrf(), 'If-Match': emptyEtag },
  });
if (archiveResponse.status !== 204) throw await archiveResponse.json();
const archivedDetail = await authenticatedFetch(
  `wallets/${walletId}/bank-accounts/${emptyAccountId}`);
const archivedEtag = archivedDetail.headers.get('ETag');
if (!archivedEtag) throw new Error('ETag ausente');
const reactivateResponse = await authenticatedFetch(
  `wallets/${walletId}/bank-accounts/${emptyAccountId}/reactivate`, {
    method: 'POST',
    headers: { 'X-XSRF-TOKEN': await getCsrf(), 'If-Match': archivedEtag },
  });
if (!reactivateResponse.ok) throw await reactivateResponse.json();
```

## Transferências

`createTransfer` pode ser chamado por dono ou membro, exige CSRF e `Idempotency-Key`. Envie IDs distintos de contas ativas na mesma carteira, `amount` positivo como string BRL de até duas casas e `effectiveDate` opcional, que quando informada deve ser hoje no fuso da carteira. A resposta `201` traz o par; o diário recebe `TRANSFER_OUT` e `TRANSFER_IN` na mesma transação. A soma dos saldos da carteira não muda e transferências não são receita/despesa. Reenvie a mesma chave e carga se a resposta for incerta; outra carga na mesma chave retorna `409 IDEMPOTENCY_KEY_CONFLICT`. Uma falha inesperada do banco devolve `500 INTERNAL_ERROR`, sem perna isolada; depois de resolver a falha, a mesma chave pode ser repetida. Outros erros: `400 INVALID_TRANSFER_ACCOUNTS`/`INVALID_AMOUNT`/`INVALID_EFFECTIVE_DATE`/`IDEMPOTENCY_KEY_REQUIRED`, `401 UNAUTHENTICATED`, `403 CSRF_INVALID`, `404 ACCOUNT_NOT_FOUND`/`WALLET_NOT_FOUND`, `409 ACCOUNT_ARCHIVED`/`WALLET_ARCHIVED`, `422 EFFECT_BEFORE_OPENING`.

```ts
type Transfer = { id: string; walletId: string; sourceAccountId: string;
  destinationAccountId: string; amount: string; effectiveDate: string;
  reversed: boolean; reversalDate: string | null };
const transferKey = crypto.randomUUID();
const transferBody = JSON.stringify({ sourceAccountId: account.id,
  destinationAccountId: '63300000-0000-4000-8000-000000000001',
  amount: '200.00', effectiveDate: '2026-12-06' });
const transferResponse = await authenticatedFetch(`wallets/${walletId}/transfers`, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
    'Idempotency-Key': transferKey },
  body: transferBody,
});
if (transferResponse.status !== 201) throw await transferResponse.json();
const transfer = await transferResponse.json() as Transfer;
```

`listTransfers` exige participação e aceita `page=0` e `size=20` (1–100); retorna `{ items, total, page, size }` com o par original e `reversed`. `reverseTransfer` exige participação, CSRF, `Idempotency-Key` e `effectiveDate` entre a data original e hoje local. Retorna `200`, `reversed: true` e duas entradas compensatórias no diário, sem apagar o histórico. Outra chave depois da reversão recebe `409 TRANSFER_ALREADY_REVERSED`; a mesma chave/carga repete a resposta salva. Contas arquivadas devem ser reativadas antes da reversão. Erros: `400 INVALID_PAGE`/`INVALID_REVERSAL_DATE`/`IDEMPOTENCY_KEY_REQUIRED`, `401 UNAUTHENTICATED`, `403 CSRF_INVALID`, `404 WALLET_NOT_FOUND`/`TRANSFER_NOT_FOUND`, `409 TRANSFER_ALREADY_REVERSED`/`ACCOUNT_ARCHIVED`/`WALLET_ARCHIVED`/`IDEMPOTENCY_KEY_CONFLICT`.

```ts
const transferList = await authenticatedFetch(`wallets/${walletId}/transfers?page=0&size=20`);
if (!transferList.ok) throw await transferList.json();
const transferPage = await transferList.json() as {
  items: Transfer[]; total: number; page: number; size: number;
};
const reversalKey = crypto.randomUUID();
const reversedResponse = await authenticatedFetch(
  `wallets/${walletId}/transfers/${transfer.id}/reverse`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'Idempotency-Key': reversalKey },
    body: JSON.stringify({ effectiveDate: '2026-12-06' }),
  });
if (!reversedResponse.ok) throw await reversedResponse.json();
const reversedTransfer = await reversedResponse.json() as Transfer;
```

## Movimentações pendentes

`createTransaction` exige participação, CSRF e `Idempotency-Key`. Envie `description` (1–255 caracteres), `type` (`INCOME`/`EXPENSE`), `amount` positivo como string BRL e `plannedDate`. `goalCode` é obrigatório para despesa, opcional para receita e independente de `categoryId`. `suggestedAccountId` é opcional e deve apontar para conta ativa da carteira. Sem `initialSettlement`, a criação não move saldo e retorna `PENDING`; com `{accountId, amount, effectiveDate}`, grava a primeira baixa e seu efeito bancário no mesmo commit. Pode retornar `PARTIAL` ou `SETTLED`; conta/data/valor inválido desfaz toda a criação. A resposta `201` traz `settledAmount`, `remainingAmount`, `overdue`, `settledLate`, datas de liquidação, versão 0 e ETag `"0"`. `listTransactions` aceita `plannedFrom`, `plannedTo`, `type`, `status`, `suggestedAccountId`, `page=0` e `size=20` (1–100), ordenando por data prevista e ID. Erros: `400 INVALID_DESCRIPTION`/`INVALID_TYPE`/`INVALID_AMOUNT`/`INVALID_PLANNED_DATE`/`INVALID_GOAL_CODE`/`INVALID_FILTER`/`IDEMPOTENCY_KEY_REQUIRED`, `401 UNAUTHENTICATED`, `403 CSRF_INVALID`, `404 WALLET_NOT_FOUND`, `409 WALLET_ARCHIVED`/`IDEMPOTENCY_KEY_CONFLICT`, `422 GOAL_REQUIRED`/`INVALID_CLASSIFICATION`/`ACCOUNT_UNAVAILABLE`/`INVALID_SETTLEMENT_AMOUNT`/`INVALID_SETTLEMENT_DATE`.

```ts
type CashTransaction = { id: string; walletId: string; description: string;
  type: 'INCOME' | 'EXPENSE'; amount: string; plannedDate: string;
  suggestedAccountId: string | null; goalCode: TargetCode | null;
  categoryId: string | null;
  status: 'PENDING' | 'PARTIAL' | 'SETTLED' | 'CANCELLED';
  settledAmount: string; remainingAmount: string; overdue: boolean;
  settledLate: boolean; lastSettlementDate: string | null;
  settledDate: string | null; version: number };
const transactionKey = crypto.randomUUID();
const transactionResponse = await authenticatedFetch(`wallets/${walletId}/transactions`, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
    'Idempotency-Key': transactionKey },
  body: JSON.stringify({ description: 'Café', type: 'EXPENSE', amount: '10.00',
    plannedDate: '2026-12-06', goalCode: 'COMFORT', categoryId: category.id }),
});
if (transactionResponse.status !== 201) throw await transactionResponse.json();
const transaction = await transactionResponse.json() as CashTransaction;
const plannedList = await authenticatedFetch(
  `wallets/${walletId}/transactions?plannedFrom=2026-12-01&plannedTo=2026-12-31&type=EXPENSE&page=0&size=20`);
if (!plannedList.ok) throw await plannedList.json();
const plannedPage = await plannedList.json() as {
  items: CashTransaction[]; total: number; page: number; size: number;
};

const alreadyPaid = await authenticatedFetch(`wallets/${walletId}/transactions`, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
    'Idempotency-Key': crypto.randomUUID() },
  body: JSON.stringify({ description: 'Compra à vista', type: 'EXPENSE',
    amount: '120.00', plannedDate: '2026-12-06', goalCode: 'FIXED_COSTS',
    initialSettlement: { accountId: account.id, amount: '50.00',
      effectiveDate: '2026-12-06' } }),
});
if (alreadyPaid.status !== 201) throw await alreadyPaid.json();
```

`getTransaction` exige participação e retorna `200` com estado, totais e ETag atual; `404 TRANSACTION_NOT_FOUND` cobre ID inexistente ou de outra carteira. `createSettlement` exige participação, CSRF e `Idempotency-Key`. Envie `accountId` ativo da mesma carteira, `amount` positivo até o saldo aberto e `effectiveDate` entre abertura da conta e hoje local. Retorna `201` com ID da baixa; o lançamento bancário é da mesma transação. Uma baixa parcial muda para `PARTIAL`; a última muda para `SETTLED` e preenche `settledDate`. A previsão continua no mês original; cada efeito bancário entra no mês de sua própria data. Se a conta sugerida foi arquivada, escolha outra ativa. Erros: `400 IDEMPOTENCY_KEY_REQUIRED`, `401 UNAUTHENTICATED`, `403 CSRF_INVALID`, `404 TRANSACTION_NOT_FOUND`/`WALLET_NOT_FOUND`, `409 WALLET_ARCHIVED`/`IDEMPOTENCY_KEY_CONFLICT`, `422 INVALID_SETTLEMENT_AMOUNT`/`INVALID_SETTLEMENT_DATE`/`ACCOUNT_UNAVAILABLE`.

```ts
type CashSettlement = { id: string; transactionId: string; accountId: string;
  amount: string; effectiveDate: string; reversed: boolean; reversalDate: string | null };
const settlementKey = crypto.randomUUID();
const firstSettlement = await authenticatedFetch(
  `wallets/${walletId}/transactions/${transaction.id}/settlements`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'Idempotency-Key': settlementKey },
    body: JSON.stringify({ accountId: account.id, amount: '5.00',
      effectiveDate: '2026-12-06' }),
  });
if (firstSettlement.status !== 201) throw await firstSettlement.json();
const settlement = await firstSettlement.json() as CashSettlement;
const updatedTransaction = await authenticatedFetch(
  `wallets/${walletId}/transactions/${transaction.id}`);
if (!updatedTransaction.ok) throw await updatedTransaction.json();
const afterPayment = await updatedTransaction.json() as CashTransaction;
```

`reverseSettlement` exige participação, CSRF, `Idempotency-Key` e `effectiveDate` igual ou posterior à data da baixa original e não futura. A conta da baixa deve estar ativa; se arquivada, peça reativação ao dono. Retorna `200` com `reversed=true` e `reversalDate`; o diário recebe uma entrada compensatória, sem apagar a original. O saldo aberto da movimentação aumenta. A mesma chave/carga repete o resultado; outra chave após o estorno retorna `409 SETTLEMENT_ALREADY_REVERSED`. Erros: `400 IDEMPOTENCY_KEY_REQUIRED`, `401 UNAUTHENTICATED`, `403 CSRF_INVALID`, `404 TRANSACTION_NOT_FOUND`/`SETTLEMENT_NOT_FOUND`/`WALLET_NOT_FOUND`, `409 SETTLEMENT_ALREADY_REVERSED`/`WALLET_ARCHIVED`/`IDEMPOTENCY_KEY_CONFLICT`, `422 ACCOUNT_UNAVAILABLE`/`INVALID_REVERSAL_DATE`.

```ts
const reversedSettlementResponse = await authenticatedFetch(
  `wallets/${walletId}/transactions/${transaction.id}/settlements/${settlement.id}/reverse`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'Idempotency-Key': crypto.randomUUID() },
    body: JSON.stringify({ effectiveDate: '2026-12-06' }),
  });
if (!reversedSettlementResponse.ok) throw await reversedSettlementResponse.json();
const reversedSettlement = await reversedSettlementResponse.json() as CashSettlement;
```

`editTransactionClassification` aceita edição parcial de `description`, `plannedDate`, `suggestedAccountId`, `goalCode` e `categoryId` em item pendente, parcial ou quitado. Também aceita `amount` final e `settlementCorrection` com `settlementId`, `accountId`, `amount` e `effectiveDate`. Exige participação, CSRF e o ETag atual em `If-Match`; devolve `200` com novo ETag. Campos omitidos permanecem, `null` remove classificação opcional. O valor final não pode ficar abaixo das baixas ativas. Uma correção de baixa reverte o efeito antigo na data original e cria substituição na data informada, na mesma transação, preservando a linha antiga. Erros: `400 INVALID_EDIT`/`INVALID_DESCRIPTION`/`INVALID_PLANNED_DATE`/`INVALID_VERSION`, `401 UNAUTHENTICATED`, `403 CSRF_INVALID`, `404 TRANSACTION_NOT_FOUND`/`SETTLEMENT_NOT_FOUND`/`WALLET_NOT_FOUND`, `409 VERSION_CONFLICT`/`WALLET_ARCHIVED`, `422 SETTLEMENTS_EXCEED_AMOUNT`/`INVALID_SETTLEMENT_AMOUNT`/`INVALID_CLASSIFICATION`/`ACCOUNT_UNAVAILABLE`/`GOAL_REQUIRED`.

```ts
const beforeEdit = await authenticatedFetch(
  `wallets/${walletId}/transactions/${transaction.id}`);
const transactionEtag = beforeEdit.headers.get('ETag');
if (!transactionEtag) throw new Error('ETag ausente');
const editedTransaction = await authenticatedFetch(
  `wallets/${walletId}/transactions/${transaction.id}`, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'If-Match': transactionEtag },
    body: JSON.stringify({ description: 'Café atualizado', goalCode: 'FIXED_COSTS' }),
  });
if (!editedTransaction.ok) throw await editedTransaction.json();

const correctionEtag = editedTransaction.headers.get('ETag');
if (!correctionEtag) throw new Error('ETag ausente');
const corrected = await authenticatedFetch(
  `wallets/${walletId}/transactions/${transaction.id}`, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'If-Match': correctionEtag },
    body: JSON.stringify({ amount: '70.00', settlementCorrection: {
      settlementId: settlement.id, accountId: account.id,
      amount: '40.00', effectiveDate: '2026-12-06' } }),
  });
if (!corrected.ok) throw await corrected.json();
```

`cancelTransaction` exige participação, CSRF, `If-Match` atual e `effectiveDate` não futura e igual ou posterior a cada baixa ativa. Retorna `204` sem corpo. O item fica `CANCELLED`, com saldo aberto lógico zero; cada baixa ativa é marcada como revertida e recebe uma entrada compensatória no diário na data informada. Histórico e auditoria permanecem. Se alguma conta da baixa estiver arquivada, reative-a antes de cancelar. Erros: `400 INVALID_VERSION`, `401 UNAUTHENTICATED`, `403 CSRF_INVALID`, `404 TRANSACTION_NOT_FOUND`/`WALLET_NOT_FOUND`, `409 TRANSACTION_CANCELLED`/`VERSION_CONFLICT`/`WALLET_ARCHIVED`, `422 INVALID_CANCELLATION_DATE`/`ACCOUNT_UNAVAILABLE`.

```ts
const cancelEtag = editedTransaction.headers.get('ETag');
if (!cancelEtag) throw new Error('ETag ausente');
const cancellation = await authenticatedFetch(
  `wallets/${walletId}/transactions/${transaction.id}`, {
    method: 'DELETE',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'If-Match': cancelEtag },
    body: JSON.stringify({ effectiveDate: '2026-12-06' }),
  });
if (cancellation.status !== 204) throw await cancellation.json();
```

`settleTransactionBatch` exige participação, CSRF e `Idempotency-Key`. Envie `type` (`INCOME` ou `EXPENSE`) e exatamente um seletor: `ids` (lista única e não vazia) ou `month` (`AAAA-MM`, pela data prevista). `accountId` e `effectiveDate` são padrões; somente no modo por IDs, `overrides` pode ajustar conta/data por `id`. O lote quita o saldo aberto de cada item, inclusive parcial. No modo mensal inclui todas as pendências daquele tipo e mês; se não houver nenhuma, responde `200` com `count: 0`, `ids: []` e `totalAmount: "0.00"`. IDs explícitos devem ser do tipo solicitado, da carteira, não cancelados e ainda abertos; qualquer falha desfaz todas as baixas. O servidor bloqueia os IDs em ordem estável. Resposta `200` inclui `count`, IDs e `totalAmount`; a mesma chave/carga repete a resposta sem novo efeito. Erros: `400 IDEMPOTENCY_KEY_REQUIRED`, `401 UNAUTHENTICATED`, `403 CSRF_INVALID`, `404 WALLET_NOT_FOUND`, `409 IDEMPOTENCY_KEY_CONFLICT`/`WALLET_ARCHIVED`, `422 INVALID_BATCH`/`ACCOUNT_UNAVAILABLE`/`INVALID_SETTLEMENT_DATE`.

```ts
const batchIds = [transaction.id, '64400000-0000-4000-8000-000000000001'];
const batchKey = crypto.randomUUID();
const batchBody = JSON.stringify({ type: 'EXPENSE', ids: batchIds,
  accountId: account.id, effectiveDate: '2026-12-06' });
const batchResponse = await authenticatedFetch(
  `wallets/${walletId}/transactions/batch-settlements`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'Idempotency-Key': batchKey }, body: batchBody,
  });
if (!batchResponse.ok) throw await batchResponse.json();
const batch = await batchResponse.json() as {
  count: number; ids: string[]; totalAmount: string;
};

const monthlyBatch = await authenticatedFetch(
  `wallets/${walletId}/transactions/batch-settlements`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'Idempotency-Key': crypto.randomUUID() },
    body: JSON.stringify({ type: 'INCOME', month: '2026-12',
      accountId: account.id, effectiveDate: '2026-12-06' }),
  });
if (!monthlyBatch.ok) throw await monthlyBatch.json();
const monthlyResult = await monthlyBatch.json() as typeof batch;
```

Em `overrides`, cada elemento deve ser um objeto com `id`; `null` ou ID fora do lote retorna `422 INVALID_BATCH` sem baixa parcial. Reenvios simultâneos com a mesma chave produzem uma única baixa e a mesma resposta.

Antes de selecionar um mês no lote, o backend materializa somente as ocorrências recorrentes projetadas daquele mês. Criar ou consultar a série não lança no diário bancário; apenas a liquidação efetiva o altera. Ao repetir o lote com a mesma chave, nem a ocorrência nem a baixa são duplicadas.

`createTransactionSeries` cria parcelamento finito ou recorrência para dono ou membro em carteira ativa. No modo `INSTALLMENTS`, envie `type`, `description`, `totalAmount` decimal, `count` (1–360), `firstDate` e `goalCode` em despesa. O total precisa ter centavos suficientes para todas as parcelas. A primeira parcela recebe a sobra de centavos; o dia original volta após meses curtos. Todas as parcelas são criadas como pendentes na mesma transação, sem alterar o banco. No modo `RECURRING`, envie `amount` por ocorrência, `intervalUnit` (`MONTH`/`YEAR`) e `intervalCount` positivo; `count` ou `untilDate` inclusiva limitam a série. Frequência bimestral é `MONTH/2`. A leitura projeta datas/valores sem gravar novas movimentações (`id: null`, `projected: true`); para série sem limite, a leitura inicial mostra doze projeções. Categoria e conta sugerida são opcionais, mas devem estar ativas e pertencer à carteira. A resposta `201` e `getTransactionSeries` contêm índices, datas e valores. Em `totalAmount`, a recorrência retorna o valor unitário, enquanto o parcelamento retorna o total contratado. Erros: `400 IDEMPOTENCY_KEY_REQUIRED`/`INVALID_GOAL_CODE`, `401 UNAUTHENTICATED`, `403 CSRF_INVALID`, `404 WALLET_NOT_FOUND`/`SERIES_NOT_FOUND`, `409 WALLET_ARCHIVED`/`IDEMPOTENCY_KEY_CONFLICT`, `422 INVALID_SERIES`/`GOAL_REQUIRED`/`INVALID_CLASSIFICATION`/`ACCOUNT_UNAVAILABLE`.

```ts
const installmentBody = JSON.stringify({ mode: 'INSTALLMENTS', type: 'EXPENSE',
  description: 'Curso', totalAmount: '100.00', count: 3,
  firstDate: '2027-01-31', goalCode: 'KNOWLEDGE' });
const installmentKey = crypto.randomUUID();
const installmentResponse = await authenticatedFetch(
  `wallets/${walletId}/transaction-series`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'Idempotency-Key': installmentKey }, body: installmentBody,
  });
if (!installmentResponse.ok) throw await installmentResponse.json();
const installment = await installmentResponse.json() as {
  id: string; occurrences: Array<{ id: string; index: number;
    plannedDate: string; amount: string }>;
};
const seriesResponse = await authenticatedFetch(
  `wallets/${walletId}/transaction-series/${installment.id}`);
if (!seriesResponse.ok) throw await seriesResponse.json();

const recurringResponse = await authenticatedFetch(
  `wallets/${walletId}/transaction-series`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'Idempotency-Key': crypto.randomUUID() },
    body: JSON.stringify({ mode: 'RECURRING', type: 'INCOME',
      description: 'Aluguel', amount: '20.00', firstDate: '2027-01-31',
      intervalUnit: 'MONTH', intervalCount: 2, count: 3 }),
  });
if (!recurringResponse.ok) throw await recurringResponse.json();
const recurring = await recurringResponse.json() as {
  id: string; occurrences: Array<{ id: string | null; index: number;
    plannedDate: string; amount: string; projected: boolean }>;
};
const futureResponse = await authenticatedFetch(
  `wallets/${walletId}/transaction-series/${recurring.id}`
  + '?from=2029-01-01&to=2029-03-31');
if (!futureResponse.ok) throw await futureResponse.json();
const futureOccurrences = (await futureResponse.json()).occurrences;
```

`getTransactionSeries` aceita `from` e `to` juntos, inclusivos e com intervalo máximo de dois anos. Para recorrência sem limite, use esses parâmetros para buscar janelas futuras além das primeiras doze projeções; a consulta não cria efeitos financeiros. Intervalo ausente ou inválido retorna `400 INVALID_FILTER`. Dois lotes mensais simultâneos com chaves distintas materializam uma única ocorrência e uma única baixa.

`changeTransactionSeriesOccurrence` permite ao membro ou dono editar (`EDIT`, com `amount` e/ou `plannedDate`) ou cancelar (`CANCEL`) somente uma projeção recorrente (`scope: "THIS_ONLY"`). Envie `If-Match` com a versão atual da série e CSRF; a resposta `200` retorna a visão atualizada e novo `ETag`. A exceção é persistida por índice: editar fevereiro não altera março, e uma ocorrência cancelada não entra no lote mensal. Uma ocorrência já materializada exige edição individual pela rota da movimentação; esta rota responde `409 OCCURRENCE_PROTECTED`. Erros adicionais: `400 INVALID_VERSION`, `401 UNAUTHENTICATED`, `403 CSRF_INVALID`, `404 SERIES_NOT_FOUND`/`WALLET_NOT_FOUND`, `409 VERSION_CONFLICT`/`WALLET_ARCHIVED`, `422 INVALID_SERIES`.

Para alterar a agenda a partir de um índice, use a mesma operação com `scope: "THIS_AND_FUTURE"` e `action: "EDIT"`. Os campos omitidos preservam seus valores e a periodicidade efetiva; a nova âncora, quando enviada, não pode anteceder a data prevista na agenda. Os índices anteriores não mudam. Uma revisão mantém os mesmos índices de ocorrência. Frequência bimestral usa `MONTH`/`2`; a versão da série aumenta uma vez por revisão.

O GET de uma série recorrente retorna `intervalUnit` e `intervalCount` em cada ocorrência, conforme a regra vigente no índice. Uma exceção individual de data ou valor mantém a periodicidade da agenda. Para alterar somente o valor de uma ocorrência e das seguintes, envie apenas o novo valor; após uma revisão, índices anteriores podem ter intervalo diferente dos posteriores. Os campos não são retornados para parcelas. O exemplo a seguir usa um pivô sem exceção que antecipe sua data; a âncora da revisão continua sujeita à validação de data da agenda.

Se uma ocorrência materializada continuar visível após o cancelamento futuro da série, sua resposta informa a última periodicidade definida para aquele índice.

```ts
const detail = await apiFetch(`wallets/${walletId}/transaction-series/${seriesId}`);
if (!detail.ok) throw await detail.json();
const series = await detail.json();
const occurrence = series.occurrences.find((item: { index: number }) => item.index === 4);
if (!occurrence) throw new Error('Ocorrência não encontrada');
const token = await getCsrf();
const response = await apiFetch(`wallets/${walletId}/transaction-series/${seriesId}/occurrences/4`, {
  method: 'PATCH',
  headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': token, 'If-Match': `"${series.version}"` },
  body: JSON.stringify({ scope: 'THIS_AND_FUTURE', action: 'EDIT', amount: '40.00',
    plannedDate: occurrence.plannedDate, intervalUnit: occurrence.intervalUnit,
    intervalCount: occurrence.intervalCount }),
});
if (!response.ok) throw await response.json();
```

Com `scope: "THIS_AND_FUTURE"` e `action: "CANCEL"`, as projeções a partir do índice pivô deixam a lista ativa. Uma revisão `EDIT` posterior no mesmo pivô pode reativar a agenda; exceções `THIS_ONLY` posteriores permanecem salvas e voltam a ser aplicadas. A ordenação das revisões é pela versão da série, evitando depender do relógio para resolver duas alterações do mesmo índice.

Ao revisar em diante, as ocorrências já materializadas e liquidadas (ou de meses passados) permanecem com seus valores originais e IDs; a resposta da revisão lista esses IDs em `protectedOccurrenceIds`. O frontend deve sinalizá-los como preservados, não recalculados. Um GET comum devolve `protectedOccurrenceIds: []`.

Para parcelamento, `changeTransactionSeriesOccurrence` aceita `scope: "THIS_ONLY"` e `action: "CANCEL"` em parcela ainda não liquidada. A resposta mantém `totalAmount` histórico, todos os índices/números e marca apenas a parcela cancelada com `cancelled: true`; ela deixa de compor a previsão ativa. Use o `ETag` atualizado para a próxima edição. Parcela já liquidada retorna `409 OCCURRENCE_PROTECTED`, e repetição com nova versão de parcela já cancelada retorna `409 OCCURRENCE_UNAVAILABLE`.

Para recalcular parcelas futuras, envie `scope: "THIS_AND_FUTURE"`, `action: "EDIT"` e `futureTotalAmount` (novo total explícito das parcelas não canceladas e não liquidadas a partir do índice). O backend reparte em centavos, dando sobras aos primeiros índices elegíveis. Exemplo: 70,01 entre duas parcelas vira 35,01 e 35,00. Parcelas anteriores ou já pagas não mudam, e `totalAmount` da série continua representando o valor contratado original. Um índice pivô já passado ou total insuficiente retorna `422 INVALID_SERIES`.

Se alguma parcela futura já tiver uma baixa ativa, ela não participa do novo total. O `200` lista seu ID em `protectedOccurrenceIds`, preserva seu valor e não altera o diário bancário; o novo total é dividido apenas entre as demais parcelas elegíveis.

`scheduleTransactionSeriesPriceChange` usa `PATCH W/transaction-series/{seriesId}/price-change` com `newAmount` e `fromOccurrenceIndex` para alterar o valor de uma recorrência a partir do índice informado, sem mudar a agenda. Envie cookies, CSRF e `If-Match` da série. O `200` expõe `previousAmount`, `newAmount`, `difference`, `firstOccurrenceIndex`, `firstOccurrenceDate` e a nova versão/`ETag`. No exemplo da Spec 06, índice 12 (dezembro de 2026) mantém 20,00; índice 13 (10/01/2027) passa a 100,00, diferença de 80,00. Índice ausente/inválido retorna `422 INVALID_SERIES`; pivô em mês anterior retorna `422 INVALID_EDIT_SCOPE`; versão antiga retorna `409 VERSION_CONFLICT`.

Quando `newAmount` é maior e a primeira ocorrência afetada cai entre hoje e o fim do próximo mês no fuso da carteira, o mesmo comando gera um alerta interno único por série/revisão. `listActiveAlerts` (`GET W/alerts`) permite ao dono e membro consultar esses alertas; não há corpo nem cabeçalhos especiais no GET além dos cookies de autenticação. O `200` é uma lista (possivelmente vazia) de `{id, seriesId, revisionNumber, firstOccurrenceIndex, firstOccurrenceDate, previousAmount, newAmount, difference}`. Sem sessão: `401 UNAUTHENTICATED`; sem acesso à carteira: `404 WALLET_NOT_FOUND`.

Se uma revisão de preço é substituída, o alerta anterior sai da lista ativa e o novo aumento elegível produz outro alerta. Cancelar a revisão futura retira o alerta atual. As linhas antigas continuam no histórico interno, com data de retirada, para auditoria.

Um processamento diário interno (02:00 UTC) reavalia aumentos agendados que ainda estavam fora da janela. Ele percorre datas não processadas da carteira em blocos de até 31 dias, grava um cursor por carteira e é idempotente; se houver atraso maior, a execução seguinte retoma o cursor. `GET W/alerts` não dispara processamento e pode retornar lista vazia até o próximo ciclo diário para um aumento que acabou de entrar na janela.

Também é possível enviar `effectiveFrom` (`AAAA-MM-DD`) no lugar de `fromOccurrenceIndex`, nunca ambos. A primeira ocorrência com data prevista igual ou posterior à vigência recebe o novo valor, respeitando cancelamentos e datas de exceções individuais. Exemplo: vigência em 01/02/2027 numa série mensal com dia 10 começa no índice de 10/02/2027. Se não houver ocorrência elegível, o backend retorna `422 INVALID_SERIES`.

```ts
const priceResponse = await authenticatedFetch(
  `wallets/${walletId}/transaction-series/${recurring.id}/price-change`, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'If-Match': '"0"' },
    body: JSON.stringify({ newAmount: '100.00', fromOccurrenceIndex: 13 }),
  });
if (!priceResponse.ok) throw await priceResponse.json();
const priceChange = await priceResponse.json() as {
  previousAmount: string; newAmount: string; difference: string;
  firstOccurrenceIndex: number; firstOccurrenceDate: string; version: number;
};
const alertsResponse = await authenticatedFetch(`wallets/${walletId}/alerts`);
if (!alertsResponse.ok) throw await alertsResponse.json();
const activeAlerts = await alertsResponse.json() as Array<{
  id: string; seriesId: string; firstOccurrenceDate: string;
  previousAmount: string; newAmount: string; difference: string;
}>;
```

```ts
const exceptionResponse = await authenticatedFetch(
  `wallets/${walletId}/transaction-series/${recurring.id}/occurrences/2`, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'If-Match': '"0"' },
    body: JSON.stringify({ scope: 'THIS_ONLY', action: 'EDIT',
      amount: '25.00', plannedDate: '2027-02-15' }),
  });
if (!exceptionResponse.ok) throw await exceptionResponse.json();
const nextVersion = exceptionResponse.headers.get('ETag');

const futureEdit = await authenticatedFetch(
  `wallets/${walletId}/transaction-series/${recurring.id}/occurrences/3`, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'If-Match': nextVersion ?? '"1"' },
    body: JSON.stringify({ scope: 'THIS_AND_FUTURE', action: 'EDIT',
      amount: '30.00', plannedDate: '2027-05-31',
      intervalUnit: 'MONTH', intervalCount: 2 }),
  });
if (!futureEdit.ok) throw await futureEdit.json();
```

`createCard` permite a dono ou membro cadastrar um cartão financeiro na carteira ativa com `name`, `creditLimit` positivo em BRL, `closingDay` e `dueDay` de 1 a 31. Exige CSRF e `Idempotency-Key`; mesma chave/carga retorna o mesmo cartão. `listCards` e `getCard` exigem apenas cookies de acesso e retornam `creditLimit`, `usedLimit`, `availableLimit`, `overLimit` e `currentCycle` calculado na data local da carteira. A lista é resumida; `getCard` também devolve `invoices`, cada uma com resumo, compras/parcelas e pagamentos, e `forecasts` com previsões recorrentes separadas das cobranças e sem impacto no limite. O ciclo fica `OPEN` até o fim do fechamento inclusivo; `dueDate` é o primeiro dia configurado estritamente posterior ao fechamento, ajustado para meses curtos. Antes de compras, `paymentStatus` é `EMPTY` e `openBalance` é `"0.00"`. Erros de criação: `400 IDEMPOTENCY_KEY_REQUIRED`, `401 UNAUTHENTICATED`, `403 CSRF_INVALID`, `404 WALLET_NOT_FOUND`, `409 WALLET_ARCHIVED`/`IDEMPOTENCY_KEY_CONFLICT`, `422 INVALID_CARD`; leitura de cartão alheio retorna `404 CARD_NOT_FOUND` ou `WALLET_NOT_FOUND`.

`updateCard` (`PATCH W/cards/{cardId}`) aceita `name` e/ou `creditLimit`, com CSRF e `If-Match` forte (`"0"`, `"1"`, etc.). Membro também pode editar. Nome e limite mudam imediatamente; `availableLimit` é recalculado na resposta e o novo `ETag` identifica a versão. Também aceita `closingDay` e `dueDay` juntos (1–31), após consultar `GET W/cards/{cardId}/configuration-preview?closingDay=20&dueDay=5`. A prévia retorna `effectiveFrom`, `firstClosingDate` e `firstDueDate`; a alteração preserva datas de faturas já persistidas e o cartão informa `configurationEffectiveFrom`. A prévia exige apenas cookie de acesso e permissão de membro; dias inválidos dão `400 INVALID_CARD_CYCLE`. Corpo vazio ou par incompleto retornam `422 INVALID_CARD`; versão antiga retorna `409 VERSION_CONFLICT`; cartão alheio retorna `404 CARD_NOT_FOUND`. Sem sessão, ambas as rotas retornam `401 UNAUTHENTICATED`; PATCH sem CSRF retorna `403 CSRF_INVALID`.

```ts
const cardResponse = await authenticatedFetch(`wallets/${walletId}/cards`, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
    'Idempotency-Key': crypto.randomUUID() },
  body: JSON.stringify({ name: 'Visa', creditLimit: '1000.00',
    closingDay: 3, dueDay: 10 }),
});
if (!cardResponse.ok) throw await cardResponse.json();
const card = await cardResponse.json() as { id: string; availableLimit: string;
  currentCycle: { closingMonth: string; closingDate: string; dueDate: string } };
const cardsResponse = await authenticatedFetch(`wallets/${walletId}/cards`);
if (!cardsResponse.ok) throw await cardsResponse.json();
const cards = await cardsResponse.json() as typeof card[];
const cardDetail = await authenticatedFetch(`wallets/${walletId}/cards/${card.id}`);
if (!cardDetail.ok) throw await cardDetail.json();
const detailedCard = await cardDetail.json() as typeof card & {
  invoices: Array<{ invoice: { closingMonth: string; openBalance: string };
    purchases: Array<{ id: string; amount: string; installmentNumber: number }>;
    payments: Array<{ id: string; amount: string; reversed: boolean }> }>;
  forecasts: Array<{ forecastId: string; seriesId: string; index: number;
    purchaseDate: string; amount: string; closingMonth: string;
    dueDate: string; dueMonth: string;
    goalCode: string;
    status: 'PREDICTED' }> };
const cardUpdate = await authenticatedFetch(`wallets/${walletId}/cards/${card.id}`, {
  method: 'PATCH',
  headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
    'If-Match': '"0"' },
  body: JSON.stringify({ name: 'Visa Gold', creditLimit: '1500.00' }),
});
if (!cardUpdate.ok) throw await cardUpdate.json();
const cardVersion = cardUpdate.headers.get('ETag');
const cyclePreviewResponse = await authenticatedFetch(
  `wallets/${walletId}/cards/${card.id}/configuration-preview?closingDay=20&dueDay=5`);
if (!cyclePreviewResponse.ok) throw await cyclePreviewResponse.json();
const cyclePreview = await cyclePreviewResponse.json() as {
  effectiveFrom: string; firstClosingDate: string; firstDueDate: string };
// Mostre as datas ao usuário antes de gravar a nova configuração.
const cycleUpdate = await authenticatedFetch(`wallets/${walletId}/cards/${card.id}`, {
  method: 'PATCH',
  headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
    'If-Match': cardVersion! },
  body: JSON.stringify({ closingDay: 20, dueDay: 5 }),
});
if (!cycleUpdate.ok) throw await cycleUpdate.json();
const updatedCycle = await cycleUpdate.json() as { configurationEffectiveFrom: string };
if (updatedCycle.configurationEffectiveFrom !== cyclePreview.effectiveFrom) {
  // Uma fatura pode ter sido criada entre a prévia e a alteração: mostre a data efetiva real.
}
```

`createCardPurchase` (`POST W/cards/{cardId}/purchases`) cria uma compra avulsa já confirmada, sem lançar saída bancária. Requer membro ou dono, cookie de acesso, CSRF, `Idempotency-Key`, descrição, valor BRL positivo, `purchaseDate` local e `goalCode`; `categoryId` é opcional e deve pertencer à carteira. `installments` opcional (1–120) reparte o valor total em faturas consecutivas; centavos excedentes ficam nas primeiras parcelas. `targetClosingMonth` (`YYYY-MM`) opcional escolhe manualmente a primeira fatura, mesmo que a data original pertença a outro ciclo; as faturas de destino não podem ter pagamentos ativos. A resposta `201` representa a primeira parcela e contém `id`, `purchaseGroupId`, `installmentNumber`, `installments`, `invoiceId`, `closingMonth`, `closingDate`, `dueDate`, classificação e versão. O fechamento é inclusivo: cartão que fecha dia 3 aloca compras de 2 e 3 de fevereiro à fatura `2027-02`, mas a de 4 de fevereiro à `2027-03`. O valor total compromete o limite imediatamente, inclusive acima do limite configurado (`overLimit: true`). Falhas: `400 IDEMPOTENCY_KEY_REQUIRED`/`INVALID_GOAL_CODE`/`INVALID_CLOSING_MONTH`, `401 UNAUTHENTICATED`, `403 CSRF_INVALID`, `404 CARD_NOT_FOUND`/`WALLET_NOT_FOUND`, `409 WALLET_ARCHIVED`/`IDEMPOTENCY_KEY_CONFLICT`/`INVOICE_HAS_PAYMENTS`, `422 INVALID_PURCHASE`/`GOAL_REQUIRED`/`INVALID_CLASSIFICATION`.

```ts
const purchaseResponse = await authenticatedFetch(
  `wallets/${walletId}/cards/${card.id}/purchases`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'Idempotency-Key': crypto.randomUUID() },
    body: JSON.stringify({ description: 'Mercado', amount: '100.00',
      purchaseDate: '2027-02-03', goalCode: 'FIXED_COSTS' }),
  });
if (!purchaseResponse.ok) throw await purchaseResponse.json();
const purchase = await purchaseResponse.json() as {
  id: string; purchaseGroupId: string; installmentNumber: number;
  installments: number; invoiceId: string; closingMonth: string; dueDate: string };
const installmentsResponse = await authenticatedFetch(
  `wallets/${walletId}/cards/${card.id}/purchases`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'Idempotency-Key': crypto.randomUUID() },
    body: JSON.stringify({ description: 'Notebook', amount: '300.01',
      purchaseDate: '2027-02-03', goalCode: 'KNOWLEDGE', installments: 3 }),
  });
if (!installmentsResponse.ok) throw await installmentsResponse.json();
// Faturas 2027-02, 2027-03 e 2027-04 recebem 100.01, 100.00 e 100.00.
const manualInvoice = await authenticatedFetch(
  `wallets/${walletId}/cards/${card.id}/purchases`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'Idempotency-Key': crypto.randomUUID() },
    body: JSON.stringify({ description: 'Mercado', amount: '50.00',
      purchaseDate: '2027-02-02', goalCode: 'FIXED_COSTS',
      targetClosingMonth: '2027-03' }),
  });
if (!manualInvoice.ok) throw await manualInvoice.json();
```

`listCardInvoices` (`GET W/cards/{cardId}/invoices`) e `getCardInvoice` (`GET W/cards/{cardId}/invoices/{closingMonth}`) exigem cookie de acesso e permissão de membro ou dono; não exigem CSRF. A lista traz totais por fatura (`confirmedTotal`, `openBalance`), `closingMonth`, `dueMonth`, `cycleStatus` (`OPEN`/`CLOSED`), `paymentStatus` (`EMPTY`/`UNPAID`/`PARTIAL`/`PAID`) e `overdue` quando há saldo após o vencimento. Use `dueMonth` na visão mensal; `closingMonth` identifica a fatura. O ciclo atual vazio é calculado sem gravar cobrança e tem `id: null`. O detalhe traz `invoice`, `purchases` e `payments` com meta, categoria e metadados de parcelamento. `closingMonth` usa `YYYY-MM`; mês inválido retorna `400 INVALID_CLOSING_MONTH`, falta de sessão `401 UNAUTHENTICATED`, carteira/cartão alheio `404 WALLET_NOT_FOUND`/`CARD_NOT_FOUND`. O `currentCycle` de `getCard` e `listCards` reflete a cobrança confirmada do ciclo aberto.

```ts
const invoicesResponse = await authenticatedFetch(
  `wallets/${walletId}/cards/${card.id}/invoices`);
if (!invoicesResponse.ok) throw await invoicesResponse.json();
const invoices = await invoicesResponse.json() as Array<{
  closingMonth: string; dueMonth: string; dueDate: string; confirmedTotal: string;
  openBalance: string; paymentStatus: 'EMPTY' | 'UNPAID' | 'PARTIAL' | 'PAID';
  overdue: boolean }>;
const invoiceResponse = await authenticatedFetch(
  `wallets/${walletId}/cards/${card.id}/invoices/${invoices[0].closingMonth}`);
if (!invoiceResponse.ok) throw await invoiceResponse.json();
const invoiceDetail = await invoiceResponse.json() as {
  invoice: typeof invoices[number]; purchases: Array<{
    id: string; amount: string; purchaseDate: string; goalCode: string;
    installmentNumber: number; installments: number }>;
  payments: Array<{ id: string; amount: string; effectiveDate: string;
    reversed: boolean; reversedEffectiveDate: string | null }> };
```

`payCardInvoice` (`POST W/cards/{cardId}/invoices/{closingMonth}/payments`) paga fatura aberta ou fechada com `accountId` ativo da mesma carteira, `amount` BRL positivo até o saldo em aberto e `effectiveDate` entre a abertura da conta e hoje na data local da carteira. Requer dono ou membro, cookie de acesso, CSRF e `Idempotency-Key`. Retorna `201` com ID do pagamento; o lançamento bancário negativo, o saldo da fatura e o limite usado mudam juntos. O pagamento não gera uma segunda despesa de orçamento. Consulte novamente fatura, cartão e conta para refletir o novo estado (`UNPAID`, `PARTIAL` ou `PAID`). Erros: `400 IDEMPOTENCY_KEY_REQUIRED`, `401 UNAUTHENTICATED`, `403 CSRF_INVALID`, `404 INVOICE_NOT_FOUND`/`CARD_NOT_FOUND`/`WALLET_NOT_FOUND`, `409 WALLET_ARCHIVED`/`IDEMPOTENCY_KEY_CONFLICT`, `422 INVALID_PAYMENT`/`ACCOUNT_UNAVAILABLE`/`INVALID_PAYMENT_DATE`/`PAYMENT_EXCEEDS_BALANCE`.

```ts
const paymentResponse = await authenticatedFetch(
  `wallets/${walletId}/cards/${card.id}/invoices/${purchase.closingMonth}/payments`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'Idempotency-Key': crypto.randomUUID() },
    body: JSON.stringify({ accountId, amount: '40.00',
      effectiveDate: new Date().toISOString().slice(0, 10) }),
  });
if (!paymentResponse.ok) throw await paymentResponse.json();
const payment = await paymentResponse.json() as {
  id: string; invoiceId: string; amount: string; effectiveDate: string };
```

`reverseCardInvoicePayment` (`POST W/cards/{cardId}/invoices/{closingMonth}/payments/{paymentId}/reverse`) recebe `effectiveDate` igual ou posterior ao pagamento original e não posterior a hoje. Exige dono ou membro, cookie de acesso, CSRF e `Idempotency-Key`. Retorna `200` com `reversed: true` e `reversedEffectiveDate`; o histórico no detalhe da fatura mantém o pagamento original, enquanto um lançamento bancário compensatório repõe caixa, dívida e limite. Estorno repetido com nova chave retorna `409 PAYMENT_ALREADY_REVERSED`; `404 PAYMENT_NOT_FOUND` protege IDs alheios; `422 INVALID_REVERSAL_DATE`/`ACCOUNT_UNAVAILABLE` valida data e conta. Sem sessão: `401 UNAUTHENTICATED`; sem CSRF: `403 CSRF_INVALID`; carteira arquivada ou conflito de chave: `409`.

```ts
const reversalResponse = await authenticatedFetch(
  `wallets/${walletId}/cards/${card.id}/invoices/${purchase.closingMonth}`
    + `/payments/${payment.id}/reverse`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'Idempotency-Key': crypto.randomUUID() },
    body: JSON.stringify({ effectiveDate: '2026-12-06' }),
  });
if (!reversalResponse.ok) throw await reversalResponse.json();
```

`moveCardPurchaseInvoice` (`POST W/cards/{cardId}/purchases/{purchaseId}/move-invoice`) aceita `targetClosingMonth` (`YYYY-MM`), `reason` (1–255 caracteres) e a `version` atual da compra. Requer membro ou dono, cookie de acesso, CSRF e `Idempotency-Key`. Origem e destino precisam estar sem pagamentos ativos; o servidor bloqueia cartão e faturas, cria a fatura de destino se necessário e registra a alocação. A resposta `200` é a compra atualizada com versão incrementada e datas efetivamente persistidas na fatura. A data original da compra, valor, classificação, limite e caixa não mudam. Para desfazer, envie outro destino e a nova versão. Erros: `400 INVALID_CLOSING_MONTH`/`IDEMPOTENCY_KEY_REQUIRED`, `401 UNAUTHENTICATED`, `403 CSRF_INVALID`, `404 PURCHASE_NOT_FOUND`/`CARD_NOT_FOUND`, `409 INVOICE_HAS_PAYMENTS`/`VERSION_CONFLICT`/`WALLET_ARCHIVED`/`IDEMPOTENCY_KEY_CONFLICT`, `422 INVALID_ALLOCATION`.

```ts
const moveResponse = await authenticatedFetch(
  `wallets/${walletId}/cards/${card.id}/purchases/${purchase.id}/move-invoice`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'Idempotency-Key': crypto.randomUUID() },
    body: JSON.stringify({ targetClosingMonth: '2027-03',
      reason: 'Operadora cobrou no ciclo seguinte', version: 0 }),
  });
if (!moveResponse.ok) throw await moveResponse.json();
const moved = await moveResponse.json() as {
  id: string; purchaseDate: string; closingMonth: string; version: number };
```

`updateCardPurchase` (`PATCH W/cards/{cardId}/purchases/{purchaseId}`) aceita `description`, `amount`, `goalCode` e `categoryId`; campos omitidos ficam iguais. `cancelCardPurchase` (`DELETE` da mesma rota) marca a compra cancelada, retira-a dos totais e libera o limite. As duas rotas exigem membro ou dono, cookie de acesso, CSRF e `If-Match` forte da versão atual (`"0"`, `"1"`); PATCH retorna a compra atualizada e o novo `ETag`, DELETE retorna `204`. Não é permitido editar nem cancelar com pagamento ativo na fatura (`409 INVOICE_HAS_PAYMENTS`), mesmo que o novo valor ainda cubra o pagamento. Uma compra cancelada deixa de aparecer no detalhe e retorna `404 PURCHASE_NOT_FOUND` para nova edição/exclusão. Outros erros: `400 INVALID_VERSION`, `401 UNAUTHENTICATED`, `403 CSRF_INVALID`, `404 CARD_NOT_FOUND`/`WALLET_NOT_FOUND`, `409 VERSION_CONFLICT`/`WALLET_ARCHIVED`, `422 INVALID_PURCHASE`/`INVALID_CLASSIFICATION`.

```ts
const updatePurchase = await authenticatedFetch(
  `wallets/${walletId}/cards/${card.id}/purchases/${purchase.id}`, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'If-Match': '"0"' },
    body: JSON.stringify({ amount: '70.00' }),
  });
if (!updatePurchase.ok) throw await updatePurchase.json();
const purchaseVersion = updatePurchase.headers.get('ETag');
const cancelPurchase = await authenticatedFetch(
  `wallets/${walletId}/cards/${card.id}/purchases/${purchase.id}`, {
    method: 'DELETE',
    headers: { 'X-XSRF-TOKEN': await getCsrf(), 'If-Match': purchaseVersion! },
  });
if (!cancelPurchase.ok) throw await cancelPurchase.json();
```

`createCardPurchaseSeries` (`POST W/cards/{cardId}/purchase-series`) cadastra recorrência de cartão com `mode: "RECURRING"`, descrição, valor BRL por ocorrência, `firstDate`, `intervalUnit` (`MONTH`/`YEAR`), `intervalCount`, `count` opcional (1–360), `untilDate` opcional e classificação de despesa. Requer membro ou dono, cookie de acesso, CSRF e `Idempotency-Key`. A resposta `201` contém a série e ocorrências `PREDICTED`; elas ainda não criam compra, não afetam limite e não mexem no caixa. `getCardPurchaseSeries` (`GET W/cards/{cardId}/purchase-series/{seriesId}`) recebe `from`/`to` opcionais em `YYYY-MM-DD`, exige apenas cookie e permissão, e calcula projeções sem gravar. Sem `count`/`to`, retorna as primeiras 12 ocorrências. Erros: `400 INVALID_SERIES_RANGE`/`IDEMPOTENCY_KEY_REQUIRED`/`INVALID_GOAL_CODE`, `401 UNAUTHENTICATED`, `403 CSRF_INVALID` na criação, `404 CARD_SERIES_NOT_FOUND`/`CARD_NOT_FOUND`/`WALLET_NOT_FOUND`, `409 WALLET_ARCHIVED`/`IDEMPOTENCY_KEY_CONFLICT` na criação, `422 INVALID_CARD_SERIES`/`GOAL_REQUIRED`/`INVALID_CLASSIFICATION`.

```ts
const seriesResponse = await authenticatedFetch(
  `wallets/${walletId}/cards/${card.id}/purchase-series`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'Idempotency-Key': crypto.randomUUID() },
    body: JSON.stringify({ mode: 'RECURRING', description: 'Streaming',
      amount: '30.00', firstDate: '2027-02-02', intervalUnit: 'MONTH',
      intervalCount: 1, count: 3, goalCode: 'COMFORT' }),
  });
if (!seriesResponse.ok) throw await seriesResponse.json();
const purchaseSeries = await seriesResponse.json() as {
  id: string; version: number; occurrences: Array<{ index: number;
    purchaseDate: string; amount: string; status: 'PREDICTED' | 'CONFIRMED' | 'CANCELLED';
    purchaseId: string | null; forecastId: string }> };
const projectedResponse = await authenticatedFetch(
  `wallets/${walletId}/cards/${card.id}/purchase-series/${purchaseSeries.id}`
    + '?from=2027-02-01&to=2027-04-30');
if (!projectedResponse.ok) throw await projectedResponse.json();
```

`confirmCardSeriesOccurrence` (`POST W/cards/{cardId}/purchase-series/{seriesId}/occurrences/{index}/confirm`) e `confirmCardPurchaseForecast` (`POST W/cards/{cardId}/purchases/{forecastId}/confirm`) são formas equivalentes de confirmar uma previsão. O `forecastId` está em cada ocorrência, no formato `seriesId:índice`; ele é estável e não exige gravar a previsão. Ambas exigem membro ou dono, cookie de acesso, CSRF e `Idempotency-Key`; retornam `201` com a compra confirmada na fatura calculada. Só então o limite é comprometido. Confirmação repetida com nova chave retorna `409 OCCURRENCE_ALREADY_CONFIRMED`; a mesma chave/carga devolve a resposta inicial. Índice fora da série retorna `400 INVALID_OCCURRENCE_INDEX`, token malformado `400 INVALID_FORECAST_ID`, IDs alheios `404 CARD_SERIES_NOT_FOUND`/`CARD_NOT_FOUND`; sem sessão `401`, sem CSRF `403`, carteira arquivada `409`.

```ts
const forecast = purchaseSeries.occurrences[0];
const confirmResponse = await authenticatedFetch(
  `wallets/${walletId}/cards/${card.id}/purchases/`
    + `${encodeURIComponent(forecast.forecastId)}/confirm`, {
    method: 'POST',
    headers: { 'X-XSRF-TOKEN': await getCsrf(),
      'Idempotency-Key': crypto.randomUUID() },
  });
if (!confirmResponse.ok) throw await confirmResponse.json();
const confirmedPurchase = await confirmResponse.json() as {
  id: string; invoiceId: string; closingMonth: string; amount: string };
```

`editCardPurchaseSeriesOccurrence` (`PATCH W/cards/{cardId}/purchase-series/{seriesId}/occurrences/{index}`) aplica exceção `scope: "THIS_ONLY"` a uma previsão. `action: "EDIT"` exige `amount` positivo e/ou `purchaseDate`; `action: "CANCEL"` marca apenas o índice como `CANCELLED`, sem criar cobrança nem afetar limite. O corpo não altera outros índices. Requer membro ou dono, cookie de acesso, CSRF e `If-Match` forte da versão da série; retorna a série atualizada e novo `ETag`. Ocorrência já confirmada retorna `409 CONFIRMED_OCCURRENCE`; versão antiga `409 VERSION_CONFLICT`; índice inválido `400 INVALID_OCCURRENCE_INDEX`; corpo inválido `422 INVALID_OCCURRENCE_EDIT`; sem sessão `401`, sem CSRF `403`, ID alheio `404 CARD_SERIES_NOT_FOUND`, carteira arquivada `409 WALLET_ARCHIVED`.

```ts
const editForecast = await authenticatedFetch(
  `wallets/${walletId}/cards/${card.id}/purchase-series/`
    + `${purchaseSeries.id}/occurrences/2`, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'If-Match': '"0"' },
    body: JSON.stringify({ scope: 'THIS_ONLY', action: 'EDIT',
      amount: '35.00', purchaseDate: '2027-03-04' }),
  });
if (!editForecast.ok) throw await editForecast.json();
const seriesVersion = editForecast.headers.get('ETag');
```

Na mesma rota `PATCH W/cards/{cardId}/purchase-series/{seriesId}/occurrences/{index}`, `scope: "THIS_AND_FUTURE"` cria uma revisão a partir do índice indicado. `action: "EDIT"` aceita novo `amount`, `purchaseDate` para o primeiro índice afetado, `intervalUnit` e/ou `intervalCount`; os demais seguem o novo intervalo. `action: "CANCEL"` cancela o índice e todos os futuros. Exceções `THIS_ONLY` anteriores prevalecem por índice; cobranças já confirmadas permanecem preservadas; edição individual de cobrança confirmada retorna `409 CONFIRMED_OCCURRENCE`. A versão da série aumenta e o novo `ETag` deve ser usado na próxima edição. Outros erros e autenticação seguem as regras da edição individual acima.

```ts
const reviseFuture = await authenticatedFetch(
  `wallets/${walletId}/cards/${card.id}/purchase-series/`
    + `${purchaseSeries.id}/occurrences/2`, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': await getCsrf(),
      'If-Match': seriesVersion! },
    body: JSON.stringify({ scope: 'THIS_AND_FUTURE', action: 'EDIT',
      amount: '35.00', purchaseDate: '2027-03-05',
      intervalUnit: 'MONTH', intervalCount: 1 }),
  });
if (!reviseFuture.ok) throw await reviseFuture.json();
```

`getMonthlyOverview` (`GET W/monthly-overview?month=YYYY-MM`) exige cookie de acesso e permissão de dono ou membro, sem CSRF. Retorna `plannedIncome` (receitas não canceladas pela data prevista), `plannedCashExpense` (valor total das despesas não canceladas pela data prevista) e `openCashExpense` (parte dessas despesas ainda não liquidada). Uma despesa de R$ 120,00 parcialmente paga em R$ 50,00 continua prevista em R$ 120,00 e tem R$ 70,00 em aberto. As faturas são agrupadas por `dueMonth`: `plannedInvoicesConfirmed` soma compras confirmadas, `plannedInvoicesProjected` soma previsões recorrentes não confirmadas e `openInvoices` desconta pagamentos ativos. `plannedExpenseConfirmed` é despesa de caixa mais compras confirmadas; `plannedExpenseWithProjections` acrescenta apenas as previsões. Pagar uma fatura não acrescenta outra despesa prevista. `cashReceived` e `cashPaid` usam a data efetiva do diário, líquidos de estornos (podem ser negativos); abertura e transferências ficam em `openingFlows`, `transfersIn` e `transfersOut`, sem inflar recebido/pago. `accounts` traz saldo por conta e `balanceTotal` a soma. `asOfDate` é o fim do mês passado ou hoje na carteira para mês atual/futuro. `targetVersion` informa a distribuição atual mesmo para mês passado. `goals` contém os seis códigos na ordem da Spec 03 com `percentage`, `budgeted` (renda prevista distribuída em centavos por maior sobra fracionária), `confirmedSpending`, `projectedAdditional` e `difference = budgeted - confirmedSpending - projectedAdditional`; diferenças negativas são permitidas. Mês inválido ou ausente retorna `400 INVALID_MONTH`, sem sessão `401 UNAUTHENTICATED`, carteira alheia `404 WALLET_NOT_FOUND`.

```ts
// Recorrências de caixa ainda não materializadas entram em plannedIncome,
// plannedCashExpense/openCashExpense e no consumo da meta; após materialização,
// a movimentação persistida substitui a projeção, sem duplicar o valor.
const overviewResponse = await authenticatedFetch(
  `wallets/${walletId}/monthly-overview?month=2027-11`);
if (!overviewResponse.ok) throw await overviewResponse.json();
const overview = await overviewResponse.json() as {
  month: string; plannedIncome: string; plannedCashExpense: string;
  openCashExpense: string; plannedInvoicesConfirmed: string;
  plannedInvoicesProjected: string; openInvoices: string;
  plannedExpenseConfirmed: string; plannedExpenseWithProjections: string;
  asOfDate: string; cashReceived: string; cashPaid: string;
  transfersIn: string; transfersOut: string; openingFlows: string;
  balanceTotal: string; accounts: Array<{ id: string; name: string;
    status: 'ACTIVE' | 'ARCHIVED'; balance: string }>;
  targetVersion: number; goals: Array<{ code: string; percentage: string;
    budgeted: string; confirmedSpending: string;
    projectedAdditional: string; difference: string }> };
```

Recorrências de caixa ainda não materializadas entram nos totais previstos pela data de ocorrência, inclusive em `plannedIncome`, `plannedCashExpense`, `openCashExpense` e consumo da meta. Depois da materialização, a movimentação persistida substitui a projeção, sem duplicidade. Projeções de cartão permanecem separadas em `plannedInvoicesProjected`.

Use a data local da carteira para `effectiveDate`, não UTC quando a diferença de fuso puder mudar o dia.

`listMonthlyOverviewItems` (`GET W/monthly-overview/items?month=YYYY-MM&page=0&size=20`) exige cookie de acesso e permissão de dono ou membro, sem CSRF. Retorna `items`, `total`, `page` e `size` (1–100). A ordenação é por `date` e depois `id`. Cada movimentação de caixa não cancelada aparece uma vez com `kind: "CASH_TRANSACTION"`; compras de crédito aparecem em uma única linha `CARD_INVOICE` por cartão/fatura no mês do vencimento, com `confirmedAmount`, `projectedAdditional` e `openAmount` separados. `detailPath` aponta ao detalhe da movimentação ou fatura. Uma fatura só prevista recebe ID estável calculado para a listagem; use `detailPath` para abrir o ciclo, não trate esse ID como o ID de uma fatura persistida. Mês inválido retorna `400 INVALID_MONTH`, paginação inválida `400 INVALID_PAGE`, sem sessão `401 UNAUTHENTICATED` e carteira alheia `404 WALLET_NOT_FOUND`.

```ts
const itemsResponse = await authenticatedFetch(
  `wallets/${walletId}/monthly-overview/items?month=2027-02&page=0&size=20`);
if (!itemsResponse.ok) throw await itemsResponse.json();
const monthlyPage = await itemsResponse.json() as {
  items: Array<{ id: string; kind: 'CASH_TRANSACTION' | 'CASH_SERIES_FORECAST' | 'CARD_INVOICE';
    date: string; type: 'INCOME' | 'EXPENSE'; confirmedAmount: string;
    projectedAdditional: string; openAmount: string; detailPath: string }>;
  total: number; page: number; size: number };
const invoiceLine = monthlyPage.items.find(item => item.kind === 'CARD_INVOICE');
// CASH_SERIES_FORECAST tem confirmedAmount 0.00, valor em projectedAdditional
// e detailPath para a série; o ID da linha é estável, mas não é persistido.
if (invoiceLine) {
  const invoiceDetail = await fetch(invoiceLine.detailPath, { credentials: 'include' });
  if (!invoiceDetail.ok) throw await invoiceDetail.json();
}

// Para abrir uma previsão recorrente de caixa:
const forecastLine = monthlyPage.items.find(item => item.kind === 'CASH_SERIES_FORECAST');
if (forecastLine) {
  const seriesDetail = await fetch(forecastLine.detailPath, { credentials: 'include' });
  if (!seriesDetail.ok) throw await seriesDetail.json();
}
```

Contas bancárias aceitam `accountType` (`CHECKING`, `INVESTMENT` ou `EMERGENCY_RESERVE`) na criação e edição. Contas antigas e criações sem o campo usam `CHECKING`; a resposta inclui o tipo.

`POST bank-accounts/{accountId}/balance-adjustments` recebe `desiredBalance` e `reason`, com `If-Match`, CSRF e `Idempotency-Key`. O lançamento assinado ajusta o saldo na data local atual, sem compor receitas, despesas ou metas. Diferença zero não gera lançamento.

O tipo de uma movimentação de caixa é fixo após a criação; o `PATCH` rejeita o campo `type`.

Transferências são imediatas: a data é definida pelo servidor no fuso da carteira. Durante a transição, `effectiveDate` é opcional e, se enviada, deve ser hoje. `description` é opcional e assume “Transferência” quando vazia.

O dono transfere a propriedade por `POST W/ownership-transfers` com `userId` de um membro existente e `If-Match` da carteira. O antigo dono torna-se membro; a versão aumenta.

O cadastro e a edição de cartão aceitam `brand`, `lastFourDigits` (texto com exatamente quatro dígitos) e `defaultAccountId` (conta ativa da carteira). Os campos podem estar vazios em cartões antigos. Na seleção de pagamento, use a conta padrão se ainda estiver ativa e permita escolher outra conta ativa.

`PATCH W/transfers/{transferId}` aceita descrição, valor e contas até `editableUntil` (72 horas após criação). Uma alteração financeira corrige as duas pernas na data original; transferência estornada ou com prazo encerrado retorna conflito.

`POST W/transactions/{transactionId}/reverse` recebe `reversalDate` e `Idempotency-Key` e cria um lançamento quitado de tipo oposto, com referência `reversalOfId`. A data deve estar entre a última baixa e hoje. Um estorno de receita pode gerar despesa sem meta: ela não entra em uma meta até receber classificação. Esse comando é distinto do estorno de uma baixa.

O corpo `201` inclui `plannedDate` como string ISO, por exemplo `"plannedDate": "2026-12-13"`. O reenvio da mesma chave e carga retorna o mesmo estorno, sem duplicar efeitos financeiros.

Movimentações materializadas de uma série incluem `seriesId` e `occurrenceIndex`; parcelas incluem também `installmentCount` nas consultas posteriores.

`GET W/recurring-occurrences?month=YYYY-MM&origin=CASH|CARD` consulta ocorrências sem criar lançamentos; `cardId` filtra a origem `CARD`. Cada item traz `seriesId`, `occurrenceIndex`, data prevista e estado; cartões incluem os meses de fechamento e vencimento.

`POST W/recurring-occurrences/confirmations` recebe `month`, `origin`, lista explícita `items` com `seriesId` e `occurrenceIndex`, e `Idempotency-Key`. Para cartão cada item informa `cardId`; para caixa informe `accountId` e `effectiveDate` no lote ou por item. A resposta informa IDs, contagem e total. A seleção é atômica.

Na edição `THIS_ONLY` de uma recorrência de cartão, `targetClosingMonth` escolhe manualmente a fatura; a confirmação preserva essa escolha. Sem escolha manual, o ciclo é calculado a partir da data da cobrança.

Compras recorrentes retornadas na fatura incluem `seriesId` e `occurrenceIndex`; compras parceladas preservam `purchaseGroupId`, `installmentNumber` e `installments`.

Na recorrência de caixa, a edição `THIS_ONLY` aceita descrição e classificação e materializa a ocorrência ainda não confirmada, sem baixa bancária.

Uma revisão `THIS_AND_FUTURE` da recorrência de caixa também aceita descrição e classificação. Ocorrências liquidadas e exceções individuais existentes são preservadas.

A edição individual ou futura de recorrência de cartão aceita descrição e classificação; exceções individuais permanecem após revisões futuras e a compra confirmada usa os dados editados.

Revisões futuras de séries de cartão preservam compras já confirmadas; elas mantêm data, valor e classificação próprios.

### Escopo de edição de recorrências (Spec 11)

Caixa e cartão comparam o mês da data efetiva **antes** do PATCH com o mês corrente no fuso da carteira. Em mês anterior, apenas `THIS_ONLY` é aceito; `THIS_AND_FUTURE` retorna `422 INVALID_EDIT_SCOPE` sem alterar a série. No mês corrente e em meses futuros, ambos são aceitos, inclusive para um dia já transcorrido dentro do mês corrente. A data enviada no corpo não muda a elegibilidade. Parcelas mantêm suas regras próprias.

Por exemplo, em 15/02/2027, consulte as ocorrências pelo GET da série e envie com CSRF e `If-Match` da versão lida:

| Ocorrência efetiva | Corpo PATCH possível |
| --- | --- |
| 07/01/2027 | `{ "scope": "THIS_ONLY", "action": "EDIT", "amount": "21.00" }` |
| 07/02/2027 | `{ "scope": "THIS_AND_FUTURE", "action": "EDIT", "amount": "30.00" }` |
| 07/03/2027 | `{ "scope": "THIS_ONLY", "action": "EDIT", "amount": "25.00" }` ou `THIS_AND_FUTURE` |

No caixa, `suggestedAccountId` permite trocar a conta prevista por uma conta ativa da mesma carteira em qualquer escopo. A leitura mensal e o GET da série informam a conta efetiva; o cartão vinculado é exposto nas ocorrências de cartão. Exceções individuais mantêm precedência e lançamentos liquidados ou cobranças confirmadas preservam seus dados; o caixa lista os IDs protegidos na resposta da revisão. Consultar ou editar uma previsão não cria baixa nem cobrança.

### Categoria opcional (Spec 12)

Entradas, saídas, recorrências de caixa e compras ou recorrências de cartão aceitam cadastro sem `categoryId`; despesas continuam exigindo `goalCode`. Na edição de uma movimentação, compra ou ocorrência, omitir `categoryId` preserva a categoria e enviar `"categoryId": null` remove o vínculo. Uma categoria informada deve estar ativa e pertencer à carteira; caso contrário, o backend retorna `422 INVALID_CLASSIFICATION`; um UUID malformado nas edições retorna `400 INVALID_REQUEST`.

### Recorrência parcelada de cartão (Spec 12)

Novos lançamentos de cartão têm modalidades exclusivas: Única, Parcelada ou Recorrente. Na criação e edição, combinar recorrência com `installments` maior que 1 retorna `422 INVALID_CARD_MODALITY` sem gravar alterações. Séries antigas que já combinavam recorrência e parcelas continuam disponíveis para consulta e confirmação; seus grupos, valores e vencimentos são preservados. A confirmação de uma série antiga retorna a primeira parcela com seu `purchaseGroupId`; a confirmação mensal em lote retorna o valor total da ocorrência. A consulta da série e a fatura permitem carregar as demais parcelas; a mesma `Idempotency-Key` repete a resposta, e outra chave para a ocorrência já confirmada retorna `409 OCCURRENCE_ALREADY_CONFIRMED`. As previsões não consomem limite. Em replay de criação anterior à migração, a resposta preservada pode omitir `installments`; interprete a ausência como 1.

`GET W/cards/{cardId}/invoices/{closingMonth}/recurring-occurrences` lista parcelas previstas e confirmadas na fatura, com `seriesId`, `occurrenceIndex`, `installmentNumber`, categoria, meta e estado. Para itens confirmados, `purchaseId` e `purchaseGroupId` identificam a compra existente; previsões usam esses campos nulos. Cada item também traz `occurrenceDescription` (descrição efetiva da ocorrência de origem), `occurrenceDate` (data efetiva ISO `YYYY-MM-DD`) e `occurrenceTotalAmount` (valor total da compra, como string decimal). `amount` continua sendo o valor da parcela na fatura. Para compras confirmadas, a descrição e a data vêm da primeira parcela persistida e o total soma o grupo; previsões usam a revisão e as exceções vigentes. A realocação não altera a data de origem.

Por exemplo, uma segunda parcela realocada pode retornar:

```json
{
  "closingMonth": "2029-02", "seriesId": "3770081c-2740-4c90-98e2-62e8dc6fd323",
  "occurrenceIndex": 1, "installmentNumber": 2, "amount": "100.00", "status": "CONFIRMED",
  "occurrenceDescription": "Curso", "occurrenceDate": "2026-12-11", "occurrenceTotalAmount": "300.00"
}
```

A consulta inclui ocorrências realocadas manualmente à fatura, mesmo que a data da ocorrência esteja fora do mês selecionado. O mês da fatura é o de fechamento; na visão mensal, despesas de cartão usam o mês de vencimento.

### Orçamento por mês (Spec 12)

`GET W/budget/months/{YYYY-MM}` retorna `configured: false` para um mês ainda não salvo, com `suggestedAmount` igual às receitas previstas e `previousAvailable` indicando se é possível repetir. Esse GET não grava orçamento. Um orçamento salvo com zero retorna `configured: true` e `plannedAmount: "0.00"`.

O proprietário usa `PUT` na mesma rota com CSRF e `If-Match` da leitura: `{ "mode": "CUSTOM", "amount": "7000.00" }`, `{ "mode": "INCOME" }` ou `{ "mode": "PREVIOUS" }`. INCOME acompanha as receitas previstas e PREVIOUS copia o valor do mês anterior na gravação; ausência do mês anterior retorna `422 PREVIOUS_BUDGET_MISSING`. `percentages`, quando fornecido, é um objeto com os seis códigos de meta somando 100; omitido, preserva a distribuição do mês ou usa o padrão da carteira no primeiro salvamento. `targets` apresenta o rateio em centavos, `authorId` o último autor e o ETag a versão.

O orçamento retorna `expenses`, `withoutGoal`, `netContributions`, `committed`, `available`, `utilization`, `alerts` e o progresso em `targets`. Despesas pagas e pendentes contam pelo valor integral uma vez; previsões são substituídas pela ocorrência efetivada. Compras de cartão entram no mês de vencimento de cada parcela, sem acrescentar novamente o pagamento da fatura. O detalhamento de despesas usa `GET W/monthly-overview/items?month=YYYY-MM`: some `confirmedAmount` e `projectedAdditional` dos itens `EXPENSE` de todas as páginas para reconciliar `expenses`.

`contributions` detalha transferências entre conta corrente e investimento ou reserva, com valores positivos para aportes e negativos para retiradas; transferências entre contas de investimento não são novos aportes. `netContributions` é a soma líquida e `committed` inclui somente sua parcela positiva, além das despesas. Uma despesa classificada em `FINANCIAL_FREEDOM` continua em `expenses`, mas não comprova aporte. Essa meta usa `direction: "MINIMUM"` e `actual` igual ao aporte líquido; as outras cinco usam `MAXIMUM`, com `exceeded` e alerta informativos. A utilização fica `null` se o orçamento não existir ou for zero.

Os tipos das contas são registrados na transferência para preservar os meses anteriores. Transferências migradas usam o tipo disponível na migração e aparecem com `estimated: true`. Alertas não bloqueiam lançamentos. Por exemplo, orçamento 7.000, receitas 5.000 e despesas 6.500 retornam disponível 500 e alerta de orçamento superior às receitas; orçamento 5.000, receitas 8.000 e despesas 6.000 retornam disponível -1.000 e alerta de orçamento excedido.

### Reajuste de recorrência de cartão

`scheduleCardSeriesPriceChange` usa `PATCH W/cards/{cardId}/purchase-series/{seriesId}/price-change`, cookies, CSRF e `If-Match` da série. Envie `{ "newAmount": "120.00", "fromOccurrenceIndex": 2 }`, ou `effectiveFrom` em vez do índice. A resposta informa `previousAmount`, `newAmount`, `difference`, `firstOccurrenceIndex`, `firstOccurrenceDate` e a nova versão. O reajuste preserva compras confirmadas, índices anteriores e exceções individuais; se a ocorrência selecionada já estiver confirmada, começa na próxima elegível.

`GET W/alerts` inclui avisos de cartão com `cardId` e `seriesId`; os demais campos seguem o aviso de caixa. Exemplo: `{ "cardId": "...", "seriesId": "...", "previousAmount": "100.00", "newAmount": "120.00", "difference": "20.00", "firstOccurrenceIndex": 2, "firstOccurrenceDate": "2027-01-10" }`. O aviso é criado uma única vez quando a primeira ocorrência está entre hoje e o fim do mês seguinte no fuso da carteira; o processamento diário ativa avisos futuros e substituições ou cancelamentos retiram os anteriores.

### Preferência de cartão por usuário e carteira

`GET W/card-preference` retorna `{ "cardId": "..." }` ou `{ "cardId": null }` para o usuário autenticado. `PUT W/card-preference` requer CSRF e recebe `{ "cardId": "..." }`; o cartão deve existir na carteira informada e ela deve estar ativa. A preferência é individual por usuário/carteira e a atualização substitui a escolha anterior. `DELETE W/card-preference` remove a preferência e retorna `204`; remover novamente também retorna `204`. Membro e proprietário podem consultar e alterar a própria preferência; outro usuário não vê nem altera a preferência alheia. A API não oferece arquivamento individual de cartão; os cartões existentes em uma carteira ativa são selecionáveis.
