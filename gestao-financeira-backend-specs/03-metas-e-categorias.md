# Spec 03 — Metas e categorias

## Metas

Os seis códigos são fixos. Cada carteira tem uma distribuição própria.

| Código | Nome | Padrão |
| --- | --- | --- |
| `FIXED_COSTS` | Custos fixos | 0,00% |
| `COMFORT` | Conforto | 0,00% |
| `GOALS` | Metas | 0,00% |
| `PLEASURES` | Prazeres | 0,00% |
| `KNOWLEDGE` | Conhecimento | 0,00% |
| `FINANCIAL_FREEDOM` | Liberdade financeira | 100,00% |

- Aceite 0 a 100, com até duas casas decimais por meta. Exija os seis códigos uma única vez e soma exata de 100,00%. Troque a distribuição em uma operação atômica e versionada. Use uma linha por carteira com os seis percentuais e `CHECK` para faixa e soma. A ausência da linha representa o padrão. A primeira gravação resolve concorrência por unicidade da carteira e versão inicial 0.
- Uma despesa comum ou compra de cartão tem exatamente um código de meta, mesmo que o percentual dele seja zero. Receita pode omitir a meta. O percentual serve para planejamento, e gastos podem ultrapassá-lo. Transferências e pagamentos de fatura são operações próprias.
- Rotas `GET/PUT W/budget/targets`. O GET devolve os seis valores e a versão.

## Categorias e subcategorias

- Cada categoria tem UUID, carteira e nome. Nome com 1 a 100 caracteres após trim, normalizado em NFC com comparação sem distinção de caixa, preservando acentos e grafia para exibição. Garanta unicidade por carteira com chave normalizada persistida. Subcategorias opcionais seguem a mesma regra dentro da própria categoria e carteira.
- Meta e categoria são campos independentes. A categoria é opcional. Quando houver subcategoria, valide que a categoria correspondente pertence à mesma carteira e corresponde à subcategoria escolhida. Admin pode renomear e arquivar classificações. Preserve vínculos históricos e rejeite novas associações a categorias ou subcategorias arquivadas.
- Rotas `GET/POST W/categories`, `PATCH/DELETE W/categories/{id}` e `GET/POST W/categories/{id}/subcategories`, `PATCH/DELETE W/categories/{id}/subcategories/{subId}`. Exclusões arquivam.

## Exportação e importação

1. Dono da origem seleciona categorias ativas e cria link em `POST W/category-exports`. Armazene snapshot somente dos nomes, hash de token aleatório de pelo menos 256 bits, autor, data de expiração (padrão 7 dias, máximo 30) e revogação. O link pode transportar o token no fragmento da URL do frontend e a API recebe o token no corpo.
2. Dono do destino escolhe a carteira de destino e envia o token em `POST W/category-imports`. Valide validade, revogação, carteira de origem ativa e destino diferente. Dentro de uma transação, crie toda categoria ausente com UUID novo. Para coincidências pelo nome normalizado, preserve a categoria existente e reporte `existing` ou `archived`, conforme seu estado. Retorne as categorias criadas e as ignoradas.
3. O mesmo link pode ser usado para mais de uma carteira. Revogue via `DELETE W/category-exports/{id}`. Revogação impede importações posteriores e preserva cópias concluídas. Subcategorias, metas, usuários e movimentações permanecem fora do snapshot. O endpoint de importação exige permissão de dono no destino, sem conceder participação na origem.

## Aceitação

- **BUD-01** Carteiras novas mostram o mesmo padrão e alterações em A são invisíveis em B. Valores 99,99%, 100,01%, códigos repetidos e escrituras concorrentes estão cobertos.
- **BUD-02** Importar cria IDs próprios no destino e repetições preservam unicidade. Alterar o nome na origem após emissão mantém o snapshot do link. Alterar no destino após importação preserva os dados da origem.
- **BUD-03** Token expirado ou revogado não cria categorias. Membro recebe 403 ao administrar categorias ou importar. Despesa com subcategoria de outra carteira ou de categoria diferente falha integralmente.
