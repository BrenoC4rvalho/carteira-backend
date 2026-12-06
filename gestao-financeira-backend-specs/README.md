# Backend de gestão financeira

Extraia o pacote no repositório do backend e use este prompt uma vez. A [Spec 00](00-como-a-ia-deve-trabalhar.md) orienta a IA a criar `PROGRESSO.md`, implementar todas as etapas em sequência e retomar pela primeira pendência caso a sessão seja interrompida.

> Execute a Spec 00 neste repositório. Divida cada spec em tarefas, implemente-as em sequência com TDD e foco em testes de integração, e acompanhe o trabalho em `PROGRESSO.md`. Documente cada endpoint no OpenAPI e mantenha o guia de integração do frontend atualizado. Faça um commit por tarefa validada e uma tag Git por spec concluída. Avance automaticamente até concluir a verificação final.

| Spec | Escopo |
| --- | --- |
| [00](00-como-a-ia-deve-trabalhar.md) | Fluxo da IA, testes e critérios de conclusão |
| [01](01-arquitetura-e-contratos.md) | Stack, monólito modular, contratos e integridade dos dados |
| [02](02-autenticacao-e-carteiras.md) | JWT em cookies, usuários, membros e autorização por carteira |
| [03](03-metas-e-categorias.md) | Seis metas, percentuais e compartilhamento de categorias |
| [04](04-contas-e-transferencias.md) | Contas bancárias, saldo inicial, extrato e transferências |
| [05](05-movimentacoes-e-liquidacoes.md) | Receitas, despesas, pagamentos, recebimentos e lotes |
| [06](06-recorrencias-parcelamentos-e-alertas.md) | Séries, edição de ocorrências, parcelas e aumento de preço |
| [07](07-cartoes-e-faturas.md) | Compras, limite, fechamento, pagamento parcial e troca de fatura |
| [08](08-visao-mensal-e-aceitacao.md) | Visão mensal, fluxo de caixa e teste completo do produto |
| [09](09-docker-ci-e-deploy.md) | Docker, PostgreSQL, CI e operação em produção |

## Decisões adotadas para a primeira versão

- O dono é o único administrador de sua carteira. O membro pode cadastrar e executar operações financeiras. A matriz completa está na Spec 02.
- Meta é um dos seis grupos fixos de orçamento. Categoria é uma classificação criada pela carteira e subcategoria é um nível opcional dentro dela. Na despesa, apenas a meta é obrigatória entre esses três campos.
- O link de categorias concede acesso a uma cópia dos nomes selecionados. O dono da carteira de destino escolhe a carteira e confirma a importação em uma única operação.
- A visão mensal distingue o planejado do caixa realizado. Compras no crédito aparecem agrupadas por fatura. Pagamentos da fatura afetam o caixa; transferências só alteram a distribuição do saldo.
- A primeira versão opera em BRL, com datas financeiras no fuso da carteira e padrão `America/Sao_Paulo`. Alertas são consultados pela API. Integração bancária, investimentos e frontend ficam para etapas futuras.

## Referências técnicas

- [Spring Modulith 2.0 e compatibilidade](https://docs.spring.io/spring-modulith/reference/2.0/index.html)
- [Spring Boot 4.0 e Testcontainers](https://docs.spring.io/spring-boot/4.0/reference/testing/testcontainers.html)
- [Spring Security e CSRF](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html)
- [Docker Compose e ordem de inicialização](https://docs.docker.com/compose/how-tos/startup-order/)
