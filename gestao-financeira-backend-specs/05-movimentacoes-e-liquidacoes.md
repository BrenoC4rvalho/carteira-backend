# Spec 05 — Movimentações e liquidações

## Modelo

Uma movimentação de caixa tem descrição, carteira, tipo `INCOME` ou `EXPENSE`, valor, data prevista, conta sugerida opcional, meta, categoria e subcategoria conforme Spec 03. Registre a data efetiva em cada liquidação. A API devolve `settledAmount`, `remainingAmount`, `lastSettlementDate` e `settledDate` quando o item estiver quitado. Para lançamentos já pagos ou recebidos no cadastro, aceite uma liquidação inicial no mesmo comando.

| Estado | Regra |
| --- | --- |
| `PENDING` | Sem liquidação e com valor em aberto |
| `PARTIAL` | Parte do valor foi liquidada |
| `SETTLED` | Valor em aberto igual a zero |
| `CANCELLED` | Cancelamento lógico e sem liquidações ativas |

Exponha `overdue` separadamente quando existe saldo em aberto e a data prevista é anterior a hoje. Exponha `settledLate` quando a quitação efetiva ocorreu depois da prevista. Uma parte paga no mês seguinte entra no caixa do mês seguinte. O previsto continua associado ao mês original.

## Comandos

| Rota | Comportamento |
| --- | --- |
| `POST/GET W/transactions` | Criar ou filtrar movimentações de caixa por período previsto, tipo, estado e conta |
| `GET/PATCH/DELETE W/transactions/{id}` | Consultar, editar ou cancelar uma ocorrência preservando histórico |
| `POST W/transactions/{id}/settlements` | Pagar ou receber valor total ou parcial com conta e data efetiva |
| `POST W/transactions/{id}/settlements/{settlementId}/reverse` | Estornar uma liquidação uma única vez, com data de efeito |
| `POST W/transactions/batch-settlements` | Liquidar itens selecionados ou todos os itens de um mês para um tipo |

- Cada liquidação exige uma conta ativa da carteira e data efetiva entre abertura da conta e hoje. Rejeite valores maiores que o saldo em aberto. Trave e verifique a movimentação antes de gravar liquidação e diário.
- Lote exige `type` e exatamente um seletor `ids` ou `month`. Aceite conta e data padrão, com ajuste por item no lote por IDs. A seleção mensal usa a data prevista e inclui todos os valores ainda abertos daquele tipo, inclusive parciais. Um lote mensal vazio retorna sucesso com zero itens. Valide cada item selecionado antes de gravar. ID repetido, cancelado, quitado, de outro tipo ou de outra carteira invalida todo o lote explícito. Use materialização do mês da Spec 06 antes de selecionar. Retorne quantidade, IDs e total liquidado. Em ambos os modos, quite o saldo em aberto de cada item selecionado.
- A edição de campos descritivos e de classificação é individual, inclusive em item quitado. Para alterar valor ou dados de uma liquidação, ofereça correção atômica via `PATCH` com valores finais e nova liquidação explicitamente informada quando houver troca. Preserve valores de liquidações que não foram corrigidas e rejeite total ativo acima do novo valor. Para corrigir uma liquidação, grave reversão e substituição com referências à original. Correções de erro usam a data original para desfazer o efeito histórico e a data informada para o efeito substituto. Um estorno isolado usa sua data efetiva, igual ou posterior à original.
- Ao cancelar, preserve o lançamento e reverta as liquidações ativas na mesma transação. A data de cancelamento deve ser igual ou posterior às liquidações revertidas. O cancelamento de uma ocorrência de série deixa a exceção registrada para evitar recriação.
- Saldo, status e auditoria devem refletir o mesmo commit. Para alterar datas previstas de ocorrências, preserve a chave original de ocorrência da série, conforme Spec 06.

## Aceitação

- **TX-01** Despesa sem meta recebe 422, despesa sem subcategoria é válida e receita sem meta é válida. Uma liquidação inicial inválida cancela toda a criação.
- **TX-02** Despesa de R$ 120,00 prevista em novembro tem R$ 50,00 pagos em novembro e R$ 70,00 em dezembro. A previsão é R$ 120,00 em novembro, a conta é debitada nos dias corretos, o estado passa por parcial e a quitação é tardia.
- **TX-03** É possível pagar uma despesa, selecionar várias, pagar todas as despesas e receber todas as receitas de um mês. IDs mistos ou conta inválida provocam rollback. Lotes concorrentes e seu reenvio não duplicam baixa.
- **TX-04** Corrigir ou cancelar lançamento pago ajusta diário e histórico auditável. Um estorno repetido e pagamentos concorrentes acima do saldo aberto falham sem efeito extra.
