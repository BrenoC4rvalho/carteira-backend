# Spec 12 do backend — Orçamento mensal e recorrências parceladas no cartão

Continuação da Spec 11 da Carteira API. Implemente sobre os modelos e contratos existentes e mantenha a classificação em nível único.

## S12-T01 — Categoria opcional em Movimentações

- Aceite criar uma entrada ou saída sem categoria, inclusive no cadastro de recorrências de caixa. Na edição, omitir `categoryId` preserva o valor atual, e enviar `categoryId: null` remove a categoria. Uma categoria informada continua sujeita às validações de carteira e estado. Preserve as regras próprias da meta (`goalCode`).
- Verificação inicial no código publicado em `main`. O validador de classificação consulta categoria apenas quando `categoryId` tem valor. A exigência existente para uma saída comum se refere à meta, que é um campo distinto. Confirme que o comportamento continua válido no código local após a Spec 11, por HTTP e no OpenAPI. [Validador de classificação](https://github.com/BrenoC4rvalho/carteira-backend/blob/main/src/main/java/br/com/carteira/budget/ClassificationAccess.java)
- Aplique a mesma semântica ao lançamento no cartão, que já oferece a opção **Sem categoria** na interface. Cubra omissão na criação, preservação na edição, remoção explícita e categoria de outra carteira.

## S12-T02 — Lançamento recorrente e parcelado no cartão

- Suporte as quatro combinações. Avulso à vista, avulso parcelado, recorrente à vista e recorrente parcelado. Preserve os fluxos existentes nas três primeiras.
- No modo combinado, cada ocorrência da recorrência representa uma nova compra. O valor informado é o total de **cada ocorrência**, dividido pelo número de parcelas daquela compra. Exemplo. R$ 300,00 recorrentes todo mês em 3 parcelas geram três parcelas de R$ 100,00 por ocorrência em faturas consecutivas, com sobreposição entre compras de meses diferentes.
- Reaproveite o calendário do cartão e a regra atual de divisão em centavos. Registre o vínculo entre série, índice de ocorrência, grupo da compra e índice de parcela. Use a mesma identidade em reenvios e após recarregar. Mostre previsões antes da confirmação sem duplicar compras efetivadas nem consumir limite prematuramente. Quando uma ocorrência for confirmada pelo fluxo existente, gere o grupo de parcelas uma única vez.
- Exponha os itens recorrentes relevantes à fatura selecionada, com identificação da fatura e da ocorrência de origem, estado, valor, categoria opcional e meta. O painel deve conseguir gerenciar a cobrança de origem sem oferecer a criação de outro grupo ao selecionar uma parcela já gerada. Preserve os escopos e proteções da Spec 11 para revisões, parcelas efetivadas e faturas pagas.
- **Aceite.** Crie os quatro modos, inclusive série parcelada que cruza o ano. Comprove o total exato de uma divisão com resto, a sobreposição de duas ocorrências, o vínculo após recarregar, a edição de uma ocorrência sem duplicidade e a idempotência da confirmação.

## S12-T03 — Planejamento independente por carteira e mês

- Modele o orçamento por carteira e competência `YYYY-MM`. Preserve três conceitos separados. Orçamento é planejamento, fluxo de caixa reflete entradas e saídas efetivas, e saldo bancário é o disponível nas contas. O orçamento pode ser maior ou menor que as receitas previstas.
- Implemente os modos **Valor personalizado**, **Baseado nas receitas** e **Repetir mês anterior**. O padrão sugerido para um mês novo é Valor personalizado, preenchido inicialmente com a estimativa das receitas e salvo somente com confirmação. No modo por receitas, a base acompanha as receitas previstas daquele mês. Repetir copia o valor planejado do mês anterior no momento da ação, sem vínculo contínuo. Se faltar mês anterior, retorne um estado que permita desabilitar essa opção.
- Use a distribuição configurada na carteira como padrão. Grave os percentuais do orçamento quando o mês for configurado e mantenha a soma exata de 100%. Alterar o padrão da carteira afeta novos meses, preservando os orçamentos já configurados. A edição explícita de um mês afeta somente aquele mês. Preserve as permissões existentes de configuração.
- Use BRL com a representação monetária do projeto. Defina o rateio de restos em centavos numa ordem estável para que a soma dos seis valores seja exatamente o orçamento planejado. Valor zero é válido e o percentual de utilização fica indisponível quando o denominador é zero. Diferencie mês sem orçamento configurado de orçamento salvo com valor zero.

## S12-T04 — Comprometimento, metas e liberdade financeira

- Para o orçamento, some despesas pagas e pendentes pela competência aplicável, contando cada obrigação uma vez, mesmo com pagamentos parciais. Parcelas de caixa comprometem o mês da parcela. Compras de cartão comprometem individualmente o mês da fatura em que cada compra ou parcela é cobrada. Use a convenção existente da carteira para mês da fatura e documente como tratar fechamento e vencimento em meses diferentes.
- Inclua as previsões recorrentes aplicáveis e substitua a previsão pela ocorrência efetivada quando ela for materializada. Exclua itens cancelados, pagamentos de fatura que já contêm compras individuais e transferências próprias do total de despesas. Consolidado e detalhamento devem reconciliar. Uma despesa sem categoria continua entrando no orçamento pela meta informada. Quando não houver meta aplicável, mostre o valor em **Sem meta**, ainda incluído no total geral.
- Calcule os limites máximos de **Custos fixos**, **Conforto**, **Metas**, **Prazeres** e **Conhecimento**. Trate **Liberdade financeira** como meta mínima. Como regra inicial, conte os aportes líquidos entre conta corrente e contas de investimento ou reserva de emergência. Uma transferência entre duas contas destinadas a investimento/reserva não é novo aporte. Retiradas de investimento/reserva para conta corrente reduzem o realizado do mês. Exponha esse realizado separadamente das despesas e do saldo de caixa.
- O total comprometido soma despesas elegíveis e o aporte líquido positivo, contado uma única vez, para mostrar quanto foi gasto ou destinado a objetivos. Uma despesa classificada em Liberdade financeira continua sendo despesa e não comprova aporte por si só. Exponha componentes separados para que a interface possa explicar a diferença.
- Retorne orçamento planejado, receitas previstas, total comprometido, disponível, utilização e progresso por meta. Dê alertas de orçamento ou limite de consumo excedido e de orçamento maior que receitas previstas. Exceder um limite não bloqueia lançamentos. Valores não utilizados não são carregados automaticamente para o próximo mês.
- **Aceite.** Com receitas de R$ 5.000, orçamento de R$ 7.000 e despesas de R$ 6.500, o orçamento fica dentro do planejado apesar do resultado de caixa negativo no cenário. Com receitas de R$ 8.000, orçamento de R$ 5.000 e despesas de R$ 6.000, o orçamento fica excedido apesar do resultado de caixa positivo. Teste ainda parcelas, cancelamento, confirmação sem duplicidade, fatura paga, transferência comum, aporte e retirada, mês sem orçamento e mudança posterior dos percentuais.

## Contrato e verificação

- Documente criação, leitura e atualização do orçamento por carteira e mês, autoria, controle de versão, modos, status, campos por meta, competência das faturas e exemplos de lançamento recorrente parcelado. Atualize OpenAPI, guia do frontend e `PROGRESSO.md`.
- Faça testes HTTP e de migração conforme aplicável, usando o Clock do projeto. Rode `./mvnw verify` com Docker. Faça commits locais por tarefa validada e feche a tag `spec-12` após verificar todos os critérios.
