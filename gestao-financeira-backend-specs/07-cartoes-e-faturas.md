# Spec 07 — Cartões e faturas

## Cartão e ciclo

- Cartão pertence à carteira e tem nome, limite configurado positivo, dia de fechamento e dia de vencimento de 1 a 31. Registre somente dados de controle financeiro do cartão. Cada fatura é identificada por cartão e `closingMonth`. Seu período vai do dia seguinte ao fechamento anterior até o fechamento atual, inclusive. Use a data local da compra no cálculo, com ajuste ao último dia de meses curtos.
- O vencimento é a primeira ocorrência do dia configurado estritamente posterior ao fechamento. Calcule a data ajustada no mês candidato antes de decidir se ela ocorre após o fechamento. Exemplo. Fechamento em 03/09 e vencimento configurado no dia 10 significam vencimento em 10/09. Fechamento em 20/09 e vencimento no dia 5 significam vencimento em 05/10.
- Guarde fechamento e vencimento em cada fatura. Mudanças de configuração entram no primeiro ciclo que começa depois do último ciclo com fatura persistida, inclusive quando houver fatura futura persistida. Exponha a data de vigência antes da gravação. O dia seguinte ao fechamento do ciclo anterior é o início do novo ciclo, mesmo após alteração da configuração. Alterar limite atualiza imediatamente o valor disponível.
- Retorne situação do ciclo `OPEN` até o fim do dia de fechamento e `CLOSED` a partir do dia seguinte. Devolva status de pagamento `UNPAID`, `PARTIAL` ou `PAID` para fatura com cobranças confirmadas, e `EMPTY` enquanto não houver cobranças. Exponha indicador de atraso para saldo confirmado aberto após o vencimento.
- A lista de cartões mostra a fatura do ciclo aberto na data local atual, com fechamento, vencimento e saldo em aberto. A visão mensal mostra as faturas com vencimento no mês. Ciclos vazios e faturas previstas podem ser calculados para leitura sem gravar cobranças. O detalhe do cartão lista suas compras e parcelas por fatura. Cada compra tem uma meta, categoria opcional e subcategoria opcional, conforme Spec 03.

## Limite e pagamento

- Limite utilizado é a soma do valor confirmado em aberto de todas as faturas do cartão, incluindo parcelas futuras confirmadas. Previsões de compras recorrentes só comprometem limite após confirmação. Limite disponível é o limite configurado menos o utilizado e pode ficar negativo. Aceite compras acima do limite e sinalize o excedente no retorno e nos detalhes.
- Permita pagar fatura aberta ou fechada, integral ou parcialmente, com conta ativa, data efetiva e valor até o saldo em aberto. Cada pagamento registra uma saída bancária e diminui simultaneamente o saldo da fatura e o limite utilizado no mesmo commit. Um pagamento antecipado total pode ser seguido de nova compra naquele ciclo e a dívida reabre. Sem pagamento a maior e sem saldo credor nesta versão.
- Um estorno de pagamento referencia o evento original, reverte o caixa e recompõe saldo e limite. Use data igual ou posterior à do pagamento. Preserve o histórico de todos os pagamentos e seus estornos. Pagamento de fatura é uma saída de caixa própria e não cria uma segunda despesa de orçamento para as compras.

## Realocação manual

- Permita mover uma compra ou parcela confirmada para uma fatura anterior ou posterior do mesmo cartão. Receba `targetClosingMonth`, motivo e versão. Preserve data da compra, ID, valor, meta e histórico de alocação. A escolha explícita pode substituir o ciclo calculado, inclusive em fatura fechada sem pagamentos ativos.
- Origem e destino devem estar sem pagamentos ativos para realocar, cancelar ou editar o valor de compra confirmada. Se houver pagamentos ativos, informe conflito. Isso impede que a edição deixe pagamentos acima do novo total ou redistribua implicitamente valores liquidados. O outro participante do lançamento e o cartão permanecem na mesma carteira. Trave o cartão e as faturas em ordem determinística durante a operação. Recalcule os dois totais na mesma transação. A mudança preserva limite utilizado e caixa.
- Exemplo. Cartão fecha dia 03. Compra feita dia 02 que a operadora só cobrou no ciclo seguinte pode ser movida para a fatura desse ciclo seguinte. Se o usuário a cadastrou diretamente no ciclo seguinte, a mesma operação permite trazê-la de volta ao ciclo que fecha no dia 03.

## Rotas

- `GET/POST W/cards` e `GET/PATCH W/cards/{cardId}`.
- `GET/POST W/cards/{cardId}/purchases`, `PATCH/DELETE W/cards/{cardId}/purchases/{purchaseId}` e `POST W/cards/{cardId}/purchases/{purchaseId}/confirm` para previsão recorrente. Uma compra avulsa normal nasce confirmada. O cadastro também pode indicar o ciclo manualmente, sujeito às regras do destino.
- `GET W/cards/{cardId}/invoices`, `GET W/cards/{cardId}/invoices/{closingMonth}`, `POST W/cards/{cardId}/invoices/{closingMonth}/payments`, `POST W/cards/{cardId}/invoices/{closingMonth}/payments/{paymentId}/reverse` e `POST W/cards/{cardId}/purchases/{purchaseId}/move-invoice`.
- Relatórios mostram `dueMonth` e `closingMonth` da fatura. A visão mensal a agrupa pelo mês de vencimento. Série de cartão segue as rotas da Spec 06. Distribua parcelas em ciclos consecutivos a partir do ciclo calculado ou escolhido para a primeira parcela. A data da compra original permanece igual nas parcelas. Se o usuário mover uma parcela, preserve a alocação das demais.

## Aceitação

- **CARD-01** Compra no dia anterior, no dia do fechamento e no dia seguinte respeitam a regra inclusiva. Teste fevereiro e vencimento no mês seguinte.
- **CARD-02** Compra confirmada de R$ 300,00 em 3 parcelas compromete R$ 300,00 imediatamente. Pagamento antecipado de R$ 40,00 na primeira fatura reduz o saldo bancário em R$ 40,00, libera R$ 40,00 de limite e deixa R$ 60,00 em aberto nessa fatura. O limite usado no cartão passa a R$ 260,00.
- **CARD-03** Mover um lançamento entre faturas do mesmo cartão muda os dois totais, preserva a data da compra e mantém o limite e caixa. Reversão da escolha manual, autorização cruzada, fatura parcialmente paga e duas operações concorrentes são cobertas.
- **CARD-04** A lista contém faturas agregadas, enquanto o detalhe lista compras e parcelas. Compras recorrentes pendentes de confirmação aparecem como previsão e deixam limite e caixa intactos.
