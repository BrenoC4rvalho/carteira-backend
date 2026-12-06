# Spec 06 — Recorrências, parcelamentos e alertas

## Formação das séries

| Modalidade | Entrada | Resultado |
| --- | --- | --- |
| `INSTALLMENTS` | Valor total, número de parcelas e primeira data | Série finita mensal, com número e valor individuais |
| `RECURRING` | Valor por ocorrência, primeira data, unidade `MONTH` ou `YEAR` e intervalo inteiro positivo | Série com quantidade, data final inclusiva ou vigência indeterminada |
| `SINGLE` | Valor e data | Uma ocorrência |

- Para parcelamento, divida em centavos inteiros e distribua a sobra de um centavo nas primeiras parcelas. R$ 100,00 em 3 fica R$ 33,34, R$ 33,33 e R$ 33,33. Limite a 360 parcelas e rejeite valor total com menos centavos que parcelas. Frequências mensal, bimestral e anual são `MONTH/1`, `MONTH/2` e `YEAR/1`.
- Ancore o calendário na primeira data. Em mês curto, use o último dia, voltando ao dia original quando existir. 31/01 gera 28/02 em ano não bissexto e 31/03. Para 29/02 anual, aplique o mesmo princípio. Somente datas previstas e vigências pertencem ao calendário.
- Movimentações comuns nascem pendentes e são confirmadas manualmente ao liquidar. Compras recorrentes de cartão são previsões até confirmação da ocorrência. Parcelas de compra confirmada no crédito são lançadas nas faturas futuras sem confirmação individual.
- Séries determinísticas e índices de ocorrência começam em 1, com unicidade por carteira, série e índice. Materialize lotes finitos de parcelas de forma transacional. Para recorrência, consultas calculam projeções sem gravar. Materialize no comando de edição, confirmação, liquidação em lote ou processamento de fechamento, restrito às ocorrências afetadas. Faça também processamento diário para alcance de alertas, com relógio injetável, execução idempotente e retomada de datas no próximo processamento de uma carteira. Processe períodos em blocos limitados. Consultas unificam projeções e ocorrências persistidas por índice, respeitando revisões e cancelamentos.

## Edição e cancelamento

- Alteração ou cancelamento recebe escopo `THIS_ONLY` ou `THIS_AND_FUTURE`. A opção individual cria uma exceção persistida pelo índice, até quando a ocorrência ainda é uma projeção. Alterar as futuras cria uma revisão com início na ocorrência selecionada. Preserve as anteriores, as liquidações existentes e as compras confirmadas em faturas que já receberam pagamento. Uma revisão incompatível com uma ocorrência protegida a preserva e devolve sua identificação.
- A alteração em diante usa os mesmos índices de ocorrência. A partir do índice escolhido, recalcule a agenda com novo intervalo e, caso informada, nova data âncora. Preserve exceções individuais posteriores e permita alterá-las em separado. Edição em diante com âncora em data anterior à data prevista da ocorrência pivô ou pivô já passado fica indisponível. Edições de ocorrências passadas são individuais.
- Em parcelamento, mantenha a contagem e os números originais. Para alterar valores futuros, receba explicitamente o novo total das parcelas afetadas ainda não liquidadas e distribua seus centavos na ordem das parcelas elegíveis. Cancelar uma parcela remove somente seu valor previsto quando o escopo for individual. Preserve o valor total contratado original como registro histórico. Em compras no crédito, aplique as restrições de fatura da Spec 07 e recalcule limite após edição ou cancelamento.
- Rotas `POST W/transaction-series`, `GET W/transaction-series/{id}` e `PATCH W/transaction-series/{id}/occurrences/{index}`. Para cartão, use as rotas equivalentes sob `W/cards/{cardId}/purchase-series`. Payload de edição contém `scope`, a versão e a ação editar ou cancelar. A edição avulsa via rota da ocorrência real equivale a `THIS_ONLY`.

## Aumento programado

- Uma recorrência aceita mudança de preço por data de vigência ou por quantidade de ocorrências iniciais. Exponha o valor anterior, novo valor, diferença e primeira ocorrência afetada. A regra só altera ocorrências elegíveis pela vigência e respeita exceções individuais.
- Gere alerta interno quando uma mudança eleva o valor da série e a primeira ocorrência afetada estiver entre hoje e o fim do próximo mês no fuso da carteira. Identifique o alerta por série e revisão. Na execução diária, reavalie alertas em aberto e retire da lista ativa alertas de revisão cancelada, substituída ou com primeira ocorrência já passada. Persista histórico de geração e disponibilidade. `GET W/alerts` retorna alertas ativos autorizados.
- Exemplo. Série mensal iniciada em 10/01/2026 por R$ 20,00, com R$ 100,00 a partir da 13ª ocorrência. Em dezembro, o alerta indica data de 10/01/2027, aumento de R$ 80,00 e novo valor de R$ 100,00. Janeiro usa o novo valor e dezembro usa o anterior.

## Aceitação

- **SER-01** Divisão de R$ 100,00 em 3, fevereiro, 31 de janeiro, ano bissexto, bimestre e fim de série.
- **SER-02** Editar apenas abril não altera maio. Alterar de maio em diante preserva abril e ocorrências já liquidadas. Cancelar uma parcela ou ocorrência mantém as demais, inclusive após repetir a materialização.
- **SER-03** Duas materializações simultâneas criam uma linha por ocorrência. Lote e fechamento encontram a projeção do mês sem efeito bancário antecipado.
- **SER-04** Relógio em dezembro produz um único alerta de aumento para janeiro e os valores aplicados antes e depois correspondem ao exemplo. Cancelar ou substituir a revisão atualiza o alerta.
