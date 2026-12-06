# Spec 04 — Contas bancárias e transferências

## Contas e diário

- Conta tem carteira, nome, status, saldo inicial com sinal e data de referência. Padrão inicial 0,00 na data local corrente. Na criação, confirme abertura e grave evento de saldo inicial no diário. Trate-o como posição inicial e exclua-o de receitas. Saldo inicial e data ficam fixos após criação.
- O diário bancário registra entradas e saídas com conta, carteira, tipo, valor, data de efeito, referência única do comando e ator. Calcule saldo atual pela soma até a data local de hoje. Mostre totais da carteira e saldo por conta. O total inclui todas as contas com saldo à data da consulta. Documente filtros de listagem sem mudar esse total.
- Proíba efeitos bancários anteriores à abertura da conta e posteriores a hoje. Aceite saldo negativo decorrente de saída e devolva indicação de saldo negativo. Use o mesmo diário para pagamentos, recebimentos, transferências e correções.
- Arquivamento pelo dono exige saldo atual zero. Se a conta estiver sugerida em pendência ou série, preserve o vínculo para histórico, sinalize a conta indisponível e exija uma conta ativa na liquidação. Preserve extrato e permita leitura histórica. A conta arquivada fica indisponível para novos efeitos. Uma correção que afete conta já arquivada exige reativação pelo dono.
- Rotas `GET/POST W/bank-accounts`, `GET/PATCH/DELETE W/bank-accounts/{id}`, `POST W/bank-accounts/{id}/reactivate` e `GET W/bank-accounts/{id}/entries`. Retorne a soma dos saldos em `GET W/bank-accounts`. A exclusão é lógica.

## Transferências

- `POST W/transfers` recebe origem, destino, valor e data efetiva. Ambas as contas devem estar ativas, ser distintas e pertencer à mesma carteira. Grave débito e crédito de valor igual na mesma transação. Se um efeito falhar, faça rollback dos dois. `GET W/transfers` lista os pares. `POST W/transfers/{id}/reverse` grava dois efeitos compensatórios uma única vez, com data informada pelo usuário e igual ou posterior à transferência original.
- Relatórios de receita, despesa e orçamento excluem transferências e suas reversões. O extrato de cada conta exibe os dois tipos com identificação da contraparte.

## Aceitação

- **ACC-01** Abrir A com R$ 1.000,00 e B com R$ 100,00 gera total de R$ 1.100,00 sem receita no mês. Transferir R$ 200,00 de A para B resulta em R$ 800,00 e R$ 300,00, com total constante.
- **ACC-02** Falha, repetição, concorrência e tentativa de transferência cruzada não geram uma perna isolada nem duplicam o par. A reversão restaura saldos e preserva o histórico.
- **ACC-03** Membro não arquiva conta. Saldo diferente de zero impede arquivamento mesmo pelo dono. Uma despesa pendente com conta sugerida arquivada exige a escolha de conta ativa para liquidar. Uma conta arquivada continua no extrato histórico.
