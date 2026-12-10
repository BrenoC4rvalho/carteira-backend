# Spec 10 — Evolução da Carteira API e confirmação mensal

Repositório `carteira-backend`. Continuação da Spec 09. Detalha alterações nas Specs 02 a 07 e fornece o contrato para a Spec 09 do frontend. `W` representa `/api/v1/wallets/{walletId}`. Os caminhos novos são propostos para o contrato.

## Cadastro e perfil

- `POST /api/v1/auth/register` passa a receber e persistir o nome junto com o e-mail e a senha. O perfil retornado por `GET /api/v1/auth/me` inclui `id`, `name` e `email`. Para contas anteriores à migração, permita preencher o nome na primeira edição.
- `PATCH /api/v1/auth/me` atualiza nome e/ou e-mail do usuário autenticado. Valide o nome após remover espaços nas extremidades. Reutilize normalização, unicidade e erro de e-mail em conflito do cadastro. O e-mail novo passa a ser usado no login após a gravação.
- `PATCH /api/v1/auth/me/password` recebe `currentPassword` e `newPassword`. Exija a senha atual, aplique a mesma política e codificador do cadastro e invalide as sessões existentes no sucesso. O fluxo então pede novo login. A troca de senha é uma operação independente de salvar o perfil. As duas rotas usam autenticação e CSRF.
- Teste cadastro com nome, edição parcial, conta antiga sem nome, conflito de e-mail, senha atual incorreta, login com a senha nova e rejeição de sessão revogada.

## Edição e estorno de movimentações

- Preserve o tipo na edição de qualquer movimentação de caixa. O backend rejeita tentativas de trocar Entrada por Saída ou Saída por Entrada. A interface mostra o tipo como fixo na edição.
- `POST W/transactions/{transactionId}/reverse` recebe `{ "reversalDate": "AAAA-MM-DD" }` e devolve uma nova movimentação. O ID identifica o lançamento original, inclusive uma parcela individual já materializada. O novo lançamento recebe tipo oposto, valor calculado conforme a regra de elegibilidade abaixo, descrição inicial `Estorno - <descrição original>` e referência auditável à origem.
- Disponibilize o estorno integral para movimentação quitada, com valor igual ao original. A data aceita vai da última baixa efetiva até hoje. Se houve baixas em várias contas, compense cada valor na respectiva conta, na data informada. A nova movimentação nasce quitada e o saldo é recalculado no mesmo commit. Preserve o lançamento original no histórico.
- O estorno aparece na listagem de movimentações e usa o mesmo fluxo de edição, inclusive para descrição, valor e datas dentro das validações normais. O vínculo de auditoria fica fixo. Reaproveite classificações compatíveis com o tipo oposto. Na falta de uma meta válida em um estorno que gera Saída, permita criação sem meta, com edição posterior da classificação. O efeito de orçamento desse caso deve ser documentado junto ao contrato.
- Garanta um estorno direto por movimentação original com referência única e controle de concorrência. A repetição com a mesma chave de idempotência devolve o resultado anterior. Uma nova tentativa de estornar a mesma origem devolve conflito. Preserve as permissões da carteira e as validações de contas. O comando de reverter uma baixa específica continua sendo uma operação distinta no contrato existente.
- Exemplo. Uma Saída quitada de R$ 120,00 em 28/11 com descrição “Mercado” gera uma Entrada de R$ 120,00 com descrição “Estorno - Mercado” na data de estorno de 02/12. O débito aparece em novembro e o crédito em dezembro.
- Teste o sentido das duas operações, baixas em múltiplas contas, data inválida, repetição, tentativa entre carteiras e edição posterior do estorno com atualização de saldo e auditoria.

## Contas bancárias e ajuste de saldo

- Exponha `accountType` no cadastro, edição e consulta, com os valores `CHECKING` (Conta corrente), `INVESTMENT` (Investimento) e `EMERGENCY_RESERVE` (Reserva de emergência). A migração proposta usa Conta corrente para contas existentes. Investimento aqui é um tipo de conta para organização.
- `POST W/bank-accounts/{accountId}/balance-adjustments` recebe o saldo desejado e um motivo. Na data corrente da carteira, calcule a diferença em relação ao saldo atual sob o mesmo controle transacional do diário e grave um ajuste assinado. Retorne o valor ajustado e o novo saldo. Preserve o saldo inicial, os lançamentos anteriores e a auditoria. Ajuste zero não cria evento.
- O ajuste aparece no extrato e compõe o saldo da conta. Exclua o ajuste das receitas, despesas e metas do mês. Siga as permissões de manutenção da conta e a convenção existente de versão e idempotência.
- Exemplo. Ajustar de R$ 970,00 para R$ 1.000,00 grava +R$ 30,00 no diário.
- Teste alteração de tipo, ajuste positivo e negativo, repetição, concorrência com outro lançamento, conta arquivada e total mensal sem receita ou despesa artificial.

## Transferências imediatas

- `POST W/transfers` efetiva débito e crédito na mesma transação. O servidor define o instante e a data local de efeito. A interface remove escolha de data e agendamento. A API rejeita uma data informada diferente do dia corrente durante eventual transição de contrato. Aceite descrição personalizada e use “Transferência” quando ela estiver vazia.
- `PATCH W/transfers/{transferId}` permite editar descrição, valor e contas. O prazo proposto é de 72 horas corridas desde a criação, medido no servidor. A edição fica bloqueada a partir do instante em que se completam 72 horas. A edição preserva a data de efeito e o instante usados para calcular o prazo. Uma transferência já estornada fica fechada para edição.
- Uma mudança financeira corrige os dois efeitos juntos, preserva o histórico e valida as contas ativas da carteira. A correção tem efeito na data original e respeita a data de abertura das contas envolvidas. Alterar só a descrição dispensa novos efeitos de saldo. Devolva o limite de edição na consulta para a interface.
- Teste os dois lados do limite de 72 horas, consistência das duas pernas, conservação do saldo total da carteira, edição repetida e falha sem gravação parcial.

## Cartões

- Inclua `brand`, `lastFourDigits` e `defaultAccountId` no cadastro, na edição e nas respostas. Valide os últimos quatro dígitos como texto com exatamente quatro algarismos, inclusive zeros à esquerda. A conta padrão deve estar ativa e pertencer à carteira do cartão. Cartões antigos podem carregar metadados vazios até a próxima atualização cadastral.
- Na tela de pagamento, pré-selecione a conta padrão se ela estiver ativa e permita escolher outra. Se estiver arquivada, solicite uma conta ativa. O usuário confirma o pagamento com a conta selecionada. Bandeira, dígitos e conta padrão entram em vigor ao salvar. Limite e datas seguem as regras do ciclo já definidas.
- Registre somente os dados cadastrais necessários. O número completo do cartão e o código de segurança ficam fora do contrato.
- Teste cadastro e edição com `0042`, conta de outra carteira, conta arquivada, pagamento com troca da conta sugerida e consulta de cartão antigo.

## Categorias e membros

- O link de categorias leva um snapshot dos nomes das categorias e de suas subcategorias ativas. A importação cria IDs próprios e preserva a hierarquia. Quando a categoria já estiver ativa no destino, acrescente apenas as subcategorias ausentes usando a normalização já adotada na carteira. Preserve as existentes e sinalize coincidências arquivadas. Links antigos que registraram só categorias continuam importando esse conteúdo. Uma repetição não duplica itens.
- `GET W/members` retorna dono e membros com ID de usuário, nome, e-mail e papel. Para contas antigas sem nome, use o e-mail como rótulo na interface até que o usuário atualize o perfil. Aplique a autorização vigente de consulta de membros no servidor.
- `POST W/ownership-transfers` recebe o ID de um membro ativo que já pertence à carteira. Apenas o dono atual pode transferir a propriedade. Atualize a referência do dono e torne o dono anterior um membro comum no mesmo commit. Toda carteira tem exatamente um dono com papel de administrador. Verifique a permissão dentro da transação e use a versão da carteira para proteger a troca concorrente.
- Teste exportação hierárquica, importação repetida, importação com categoria existente, acesso entre carteiras, atualização dos dados de perfil na listagem e corridas entre troca de dono e remoção do destinatário.

## Recorrências e parcelas do mês

### Consulta e elegibilidade

- Exponha uma consulta mensal de ocorrências recorrentes da carteira com filtro por origem (fora do cartão ou cartão) e por cartão quando aplicável. Aceite mês no formato `YYYY-MM`, com datas interpretadas no fuso da carteira. Use as projeções e ocorrências existentes para compor o resultado. A consulta não grava lançamentos nem altera saldo, fatura ou limite.
- Use mês previsto para recorrências fora do cartão. Para cartão, agrupe pelo mês da data prevista da cobrança e mostre ainda o mês de vencimento e a fatura de destino. A mudança de mês na consulta mensal não altera o ciclo da fatura.
- A resposta distingue itens a confirmar, confirmados e cancelados quando estes forem incluídos para histórico. Um item materializado por edição ou processamento continua a confirmar enquanto não tiver sido efetivado pelo fluxo aplicável. Ignore ocorrências canceladas na seleção. Preserve apenas uma linha por ocorrência quando houver projeção e registro persistido.
- Retorne a identidade estável `seriesId` e `occurrenceIndex`, origem, tipo, data prevista, valor, descrição, estado, identificador do lançamento real quando existir e conta sugerida ou dados de cartão e fatura. Use chave estável também após recarregar a tela.

### Contrato mensal proposto

| Operação | Entrada | Resultado |
| --- | --- | --- |
| `GET W/recurring-occurrences` | `month`, origem `CASH` ou `CARD`, `cardId` opcional para cartão | Ocorrências do mês, estados e dados necessários para confirmar |
| `POST W/recurring-occurrences/confirmations` | Mês, origem, itens da seleção com `seriesId`, `occurrenceIndex` e dados de confirmação aplicáveis, além de `Idempotency-Key` | Resultado de uma confirmação individual ou múltipla com IDs, estados, quantidade e totais confirmados |
| `POST W/cards/{cardId}/purchase-series/{seriesId}/occurrences/{index}/confirm` | Identidade da ocorrência e cabeçalhos do contrato vigente | Confirmação individual de cartão já publicada |

### Confirmação manual

- A carteira e o mês delimitam as ocorrências apresentadas. A operação recebe os identificadores selecionados e valida novamente a elegibilidade em servidor. Permita confirmar uma ocorrência, várias escolhidas ou todas as elegíveis exibidas mediante ação explícita de selecionar todas. Use IDs explícitos para que uma ocorrência que entrou na lista após a consulta não seja confirmada sem ter sido mostrada.
- **Fora do cartão.** A confirmação materializa a ocorrência quando necessário e dá baixa no saldo em aberto como pagamento ou recebimento, na mesma transação. Use a conta ativa e a data efetiva informadas, com valores padrão e ajustes por item no lote. A data efetiva pode anteceder o vencimento, respeitando a abertura da conta e o dia corrente.
- **No cartão.** Reuse a confirmação de ocorrência da série em `POST W/cards/{cardId}/purchase-series/{seriesId}/occurrences/{index}/confirm`. A compra confirmada entra na fatura aplicável e compromete limite. O efeito no saldo bancário acontece no pagamento da fatura. Preserve a alocação manual válida e aplique as regras de ciclo e faturas existentes. Se a data da cobrança for ajustada antes de confirmar, recalcule a fatura quando a alocação ainda seguir o ciclo automático.
- Para seleção múltipla, reutilize o serviço de confirmação de cada origem. Valide o conjunto e aplique uma transação atômica por ação e origem. Retorne IDs e totais confirmados, com informação suficiente para localizar itens inválidos. Em falha, preserve o estado de toda a seleção. Reenvios com a mesma chave são idempotentes. Corridas entre confirmação unitária, em lote e baixa mensal não duplicam uma ocorrência ou seus efeitos. O mecanismo de lote mensal existente continua respeitando as operações já efetuadas.
- Permita conferir os valores antes de confirmar. Use a edição de ocorrência para corrigir datas ou valores com o escopo desejado, seguida da confirmação. A passagem da data prevista, por si só, não confirma uma recorrência.

### Parcelamento, edição e reajuste

- Fora do cartão, divida o total em parcelas mensais, preserve valores exatos em centavos e permita baixas parciais e totais pelos fluxos atuais. No cartão, confirmar a compra parcelada uma vez distribui as parcelas em faturas consecutivas e compromete o valor total. A confirmação mensal atende às séries recorrentes. Parcelas já geradas de uma compra não exigem nova confirmação.
- Exponha `seriesId`, `occurrenceIndex` e `installmentCount` quando aplicável nos lançamentos retornados após recarregar, com metadados equivalentes para compras de cartão. Exemplo. R$ 100,00 em três vezes gera R$ 33,34, R$ 33,33 e R$ 33,33.
- Preserve calendário ancorado, edição `THIS_ONLY` e `THIS_AND_FUTURE`, cancelamento de ocorrência, encerramento futuro, reajuste programado e alertas. Permita revisar descrição e classificação de ocorrências elegíveis, aplicando as validações já usadas no lançamento. Edições futuras preservam liquidações e respeitam as regras de faturas com pagamentos ativos.
- Teste mês com itens fora do cartão e no cartão, troca de mês, pagamento em lote existente, ocorrência persistida por edição, repetição concorrente, atualização de limite sem saída bancária na confirmação de cartão, seleção inválida e preservação do vínculo de parcela após uma nova sessão.

## Decisões de produto em validação

Nesta versão, o fluxo proposto confirma recorrências fora do cartão com baixa imediata e usa o mês previsto da cobrança no cartão. A confirmação pode ser individual ou por seleção, incluindo selecionar todas as ocorrências exibidas. O estorno proposto é integral para movimentações quitadas. A transferência pode ter descrição, valor e contas editados em até 72 horas corridas. Essas decisões devem ser validadas antes da implementação.

## Verificação da entrega

- Atualize a documentação OpenAPI e o guia de integração junto às mudanças de contrato. Mantenha compatibilidade de leitura para usuários, contas, cartões, transferências e links existentes.
- Cubra fluxos, migrações, permissões e casos de concorrência com testes de integração conforme a Spec 00 e a infraestrutura existente do backend. Registre em `PROGRESSO.md` as tarefas concluídas e as verificações executadas.
