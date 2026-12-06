# Spec 08 — Visão mensal e aceitação

## Contrato

`GET W/monthly-overview?month=YYYY-MM` devolve totais do mês. `GET W/monthly-overview/items?month=YYYY-MM` lista itens previstos da carteira, paginados e ordenados por data e ID. Use os contratos públicos dos módulos. As compras de crédito aparecem na lista mensal através de uma linha por fatura, vinculada à rota de detalhe do cartão. Ofereça dados de conciliação por conta, sem expor informação de outra carteira.

| Indicador | Fonte e regra |
| --- | --- |
| Receitas previstas | Movimentações de entrada não canceladas pela data prevista |
| Despesas previstas de caixa | Movimentações de saída não canceladas pela data prevista, com valor total e saldo em aberto em campos separados |
| Faturas previstas | Faturas pelo mês de vencimento, com compras confirmadas e projeções em campos separados |
| Despesas previstas totais | Despesas previstas de caixa mais valores de faturas, sem adicionar pagamentos já efetuados. Exponha total confirmado e total com projeções |
| Caixa recebido | Liquidações de receita pelo efeito bancário do mês, líquido de estornos |
| Caixa pago | Liquidações de despesa e pagamentos de fatura pelo efeito bancário do mês, líquido de estornos |
| Orçamento por meta | Receitas previstas do mês multiplicadas pela distribuição atual da carteira, com consumo pela meta das despesas previstas e das parcelas ou compras no crédito, conforme mês de vencimento da fatura |
| Saldos | Saldo por conta no fim do mês ou em hoje, quando o mês inclui hoje. Em mês futuro, identifique `asOfDate` com a data de hoje e entregue o saldo atual |

- Calcule metas em centavos, arredonde inicialmente para baixo e distribua os centavos restantes por maior sobra fracionária, com desempate pela ordem dos seis códigos na Spec 03. Exponha previsto confirmado, projeção adicional, valor orçado e diferença. Ao consultar mês passado, use a distribuição atual e devolva a versão dos percentuais.
- Mostre cancelamentos e estornos nas rotas de histórico. No previsto, lançamento cancelado sai do total. No realizado, a compensação entra no mês de sua data efetiva, inclusive quando ela difere da data original. Totais líquidos podem ser negativos quando estornos superam liquidações no mês. Use as regras de correção da Spec 05 para ajustes retroativos.
- Transferências e saldo de abertura não integram o recebido ou pago. Apresente-os separadamente na conciliação bancária. O orçamento por meta consolida o valor das compras nas faturas e mantém pagamentos fora do cálculo para evitar duplicidade.

## Cenário integrado obrigatório

Crie duas carteiras com o mesmo dono e um membro em apenas uma. Usando login real e CSRF, verifique o fluxo no backend com PostgreSQL e datas controladas.

1. O dono cria categorias na carteira A, emite link e importa na B. O membro de A não pode importar em A e não pode ler a carteira B.
2. Em A, abra conta 1 com R$ 1.000,00 e conta 2 com R$ 0,00 em 01/11. Transfira R$ 200,00 da primeira para a segunda. Total permanece R$ 1.000,00.
3. Cadastre receita de novembro de R$ 500,00 e faça o recebimento mensal na conta 1. Cadastre despesa de R$ 120,00 para 15/11 com meta, paga em R$ 50,00 em novembro e R$ 70,00 em dezembro, na conta 1. Reenvie o lote de recebimento com a mesma chave.
4. Cadastre compra parcelada de R$ 100,00 em três vezes. Para o teste, use fechamento dia 3, vencimento dia 10 e data de compra em 02/11. Derive o ciclo inicial da compra e distribua as parcelas nos três ciclos consecutivos. Mova a primeira parcela de R$ 33,34 da fatura de novembro para a de dezembro. Pague R$ 20,00 da fatura de dezembro pela conta 1.
5. Em novembro, preveja despesa de caixa de R$ 120,00 e nenhuma compra na fatura. O caixa registra R$ 500,00 recebidos, R$ 50,00 pagos e R$ 1.450,00 de saldo total. Em dezembro, mostre fatura de R$ 66,67 com R$ 46,67 em aberto e caixa pago de R$ 90,00. O saldo total termina em R$ 1.360,00. O utilizado do cartão termina em R$ 80,00, incluindo a parcela de janeiro.
6. Com relógio em dezembro, crie a série de R$ 20,00 com aumento para R$ 100,00 em janeiro descrita na Spec 06. Consulte o alerta duas vezes e confirme que há uma única ocorrência do alerta.
7. Provoque falha de validação em lote com um ID da carteira B. Confirme que os saldos e extratos de ambas as carteiras preservam o estado anterior.

## Aceitação

- **VIEW-01** O cenário integrado passa e confere o histórico, valores do período, saldos e limite.
- **VIEW-02** Um cenário confirma arredondamento por meta, excesso de gasto permitido, transferência sem impacto em receita e pagamento de fatura sem despesa de orçamento duplicada.
