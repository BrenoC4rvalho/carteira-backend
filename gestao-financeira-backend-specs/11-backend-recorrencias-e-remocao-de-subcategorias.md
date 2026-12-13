# Spec 11 do backend — Recorrências e remoção de subcategorias

Continuação da Spec 10 da Carteira API. Esta entrega define o contrato consumido pela Spec 11 do frontend. A referência visual mostra o novo fluxo de edição. [Mockup do modal de recorrências](https://chatgpt.com/s/m_6b1e0f08b4788191bb166f7c6455a201)

## S11-T01 — Categoria única e migração dos dados

- Simplifique a classificação para um único nível de categorias no domínio, incluindo caixa, séries, compras e séries de cartão, conforme aplicável. Entradas que antes usavam subcategoria passam a usar categoria da carteira para a mesma finalidade. Mantenha a meta como um campo separado.
- Mapeie cada referência existente a subcategoria para a categoria pai da mesma carteira. Preserve a categoria já associada quando ela for válida e compatível com o vínculo. Antes da migração destrutiva, verifique inconsistências como pai ausente, vínculos incompatíveis e referências cruzadas entre carteiras. Trate-as explicitamente e interrompa a etapa destrutiva se sobrar uma classificação sem destino confiável.
- Preserve IDs de lançamentos, séries e ocorrências, valores, datas, baixas, saldos, faturas e histórico financeiro. Preserve o histórico de auditoria já gravado. Quando um registro histórico já armazena o nome da subcategoria como texto, mantenha esse texto como parte do registro histórico.
- Remova o modelo operacional de subcategorias, os campos e filtros de API, as rotas de manutenção e as dependências de persistência após migrar as referências. Atualize exportação e importação para um único nível. Para links antigos ainda válidos, importe as categorias principais e ignore os dados aninhados de subcategoria. Preserve regras de autorização, validade e deduplicação.
- Coordene a atualização do contrato com a Spec 11 do frontend. Documente a ordem de implantação, os campos e endpoints removidos e o comportamento dos links antigos.
- **Aceite.** Migre uma base representativa da versão anterior, incluindo lançamentos, séries, cartão e links existentes. Comprove que os vínculos foram convertidos e que os totais, a classificação por categoria e a auditoria continuam consistentes. Valide também uma base nova.

## S11-T02 — Ocorrências disponíveis desde o início

- Uma série recorrente ativa aparece no planejamento desde a sua primeira ocorrência, seguindo a frequência cadastrada, sem exigir confirmação mensal para aparecer. Permita vigência indeterminada e respeite término ou cancelamento já configurados. Preserve as regras próprias de parcelamento.
- No cadastro ou na configuração inicial da série, grave valor, frequência, categoria, conta ou cartão e meta, conforme o tipo e as regras vigentes. Cada ocorrência projetada ou materializada deve expor os valores efetivos após aplicar as revisões e exceções relevantes. Para caixa, exponha a conta prevista. Para cartão, preserve o cartão vinculado e os metadados aplicáveis.
- Use a identidade estável da ocorrência e preserve `intervalUnit` e `intervalCount` efetivos por índice. Na consulta mensal, preserve a regra de referência da ocorrência para caixa e cartão. Consultar ou editar uma previsão não gera automaticamente pagamento, recebimento ou cobrança confirmada. As operações financeiras continuam em seus fluxos próprios.
- **Aceite.** Consulte o primeiro mês e um mês futuro de uma série ativa sem confirmação. Confira a presença dos dados cadastrados, a periodicidade, a ausência de duplicidade após materializar a ocorrência e a ausência de movimentação financeira causada pela consulta.

## S11-T03 — Edição individual e em diante pelo mês da ocorrência

- Use o mês de referência da ocorrência efetiva antes da edição, comparado ao mês atual com o `Clock` e o fuso do projeto. Um dia anterior dentro do mês atual continua pertencendo ao mês atual. Alterar a data no payload não pode mudar a elegibilidade do escopo dessa operação.
- Em mês anterior, permita somente `THIS_ONLY` para ocorrência elegível. Rejeite `THIS_AND_FUTURE` sem gravar alterações. No mês atual e nos futuros, permita `THIS_ONLY` e `THIS_AND_FUTURE`. Aplique a mesma regra em caixa e cartão.
- `THIS_ONLY` altera só o índice escolhido. `THIS_AND_FUTURE` aplica a revisão a partir desse índice, inclusive, e preserva índices anteriores. Mantenha as regras de precedência de exceções e as proteções referentes a liquidações e faturas. Informe no contrato como itens protegidos são retornados ou tratados.
- Permita alterar valor, categoria, conta e meta quando aplicáveis, conforme o escopo escolhido. Preserve campos fora do pedido, inclusive a periodicidade efetiva e as datas quando a edição alterar somente o valor. Preserve validações de vínculo com carteira, permissões e controle de versão.
- **Aceite.** Com o relógio fixado em 15 de fevereiro, valide `THIS_ONLY` em janeiro e a rejeição de `THIS_AND_FUTURE` para janeiro. Valide ambos os escopos em 7 de fevereiro e em março para ocorrências elegíveis. Confira a virada do mês, os índices anteriores intactos, a leitura após revisão e as proteções de lançamentos já efetivados.

## Verificação e entrega

- Atualize o OpenAPI, o guia do frontend e `PROGRESSO.md`. Inclua exemplos de consulta e edição nos três períodos, a migração de classificação e os erros de escopo.
- Cubra a migração e as regras de caixa e cartão com testes de integração HTTP. Rode os testes afetados e `./mvnw verify` com Docker. Registre evidências e faça um commit local em inglês por tarefa validada. Crie a tag `spec-11` após o fechamento, conforme o padrão do projeto.
