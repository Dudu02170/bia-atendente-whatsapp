# Fluxo do n8n

`bia-atendimento.json` é o fluxo completo da Bia, com 23 nós.

## Como importar

1. Abra o n8n em http://localhost:5678.
2. Vá em **Workflows → Import from File** e escolha `bia-atendimento.json`.
3. Em banco já existente, aplique as migrações revisadas `sql/migrations/002-resposta-origem.sql` e depois `sql/migrations/003-vinculos-historico-resposta.sql` antes de importar o workflow atualizado; valide primeiro numa cópia isolada. Banco novo recebe a coluna no inicializador `sql/01-schema.sql`. Não recrie o volume existente.
4. Crie uma credencial **Postgres** apontando para o banco do `docker-compose` (host `postgres`) e selecione-a nos nós de banco.
5. A chave da Anthropic e a da Evolution API são lidas do `.env` pelas variáveis `ANTHROPIC_API_KEY`, `EVOLUTION_API_KEY` e `EVOLUTION_INSTANCE_NAME`. Nada fica escrito no fluxo.
6. Troque os produtos de exemplo (`PROD-A`, `PROD-B`, `PROD-PRO`) nos nós **Base de produtos** e **Base de links oficiais** pelos produtos do seu negócio.

## Etapas do fluxo

| Etapa | Nós |
| --- | --- |
| Receber | Webhook → Filtrar e Extrair Dados (só mensagens recebidas, ignora as enviadas pelo próprio número) |
| Registrar | Criar ou Atualizar Lead → Salvar mensagem do cliente |
| Agrupar | Wait (10 s) → Verificar última mensagem: seleciona a última entrada do telefone com role=user; entradas antigas não passam pela comparação. Não garante idempotência de eventos repetidos |
| Checar humano | Verificar última mensagem relê bot_ativo do lead após Wait; If exige bot_ativo_atual e última mensagem como booleanos true |
| Contexto | Buscar últimas mensagens (8) → Montar contexto |
| Entender | Detectar intenção → Base de produtos → Base de links oficiais → Switch |
| Responder | Catálogo, detalhe de linha e lead de anúncio têm respostas prontas; o resto vai para Chamar IA (Claude) |
| Revisar | Limpar resposta final → Validador final (remove Markdown, links inventados e promessas que a empresa não pode cumprir) → Autorizar envio atual (relê pausa/última entrada) |
| Enviar | Enviar mensagem (Evolution API) → Envio confirmado → Salvar resposta Bot (resposta + histórico em uma instrução SQL) |

## Validação da entrada
O nó Filtrar e Extrair Dados descarta estruturas/tipos malformados antes de acessar texto, JID e timestamp. Aceita os formatos já suportados (conversation, texto estendido e legendas de imagem/vídeo), com JID numérico no domínio exato @s.whatsapp.net. O timestamp pode ser número ou texto numérico representável por Date e sai normalizado como número. Esse filtro não verifica a existência do número nem substitui a prevenção de processamento duplicado. Regressões e limites estão em ../qa/README.md.

## Verificação da última entrada
Salvar mensagem do cliente grava role=user; Verificar última mensagem usa o mesmo papel, ordenando pelo ID e ignorando respostas assistant. A decisão compara message_id quando presente e conserva o fallback por texto quando ausente. A correção não muda o gate que também exige bot ativo. Os testes Java executam as consultas reais em banco descartável, sem executar o runtime n8n nem enviar mensagens. A prevenção completa de duplicidade e recuperação após falhas ainda é pendência em ../qa/KNOWN_ISSUES.md.

## Preservação dos metadados na entrada SQL
Criar ou Atualizar Lead e Salvar mensagem do cliente escapam apóstrofos de messageId/tipoMensagem ao gerar literais SQL, como já fazem para nome e texto. IDs e tipos textuais mantêm seu conteúdo original nos retornos e no histórico. ID vazio continua NULL no banco; a unicidade existente não impede que o fluxo responda novamente ao mesmo evento. Os testes dessas consultas usam PostgreSQL descartável; não validam o runtime n8n ou outras consultas do workflow.

## Falhas de envio
Envio confirmado exige o booleano enviado=true retornado por Enviar mensagem antes de alcançar Salvar resposta Bot e Salvar mensagem. A saída false fica sem conexão: a informação de erro continua na saída do remetente para inspeção da execução, sem gravar uma resposta como enviada. Não há retry automático. O sinal é o resultado do remetente existente, não uma confirmação de entrega/leitura do WhatsApp. Os testes do remetente usam HTTP simulado e os testes do gate inspecionam o grafo; não são execução n8n ou integração Evolution.

## Persistência atômica após envio confirmado
Salvar resposta Bot grava o registro assistant em mensagens_whatsapp e as linhas entrada/saída em mensagens em uma única instrução SQL com CTEs. Usa a linha realmente inserida para telefone/resposta e a referência existente ao filtro para a entrada, com escape de apóstrofos. O lead_id continua sendo procurado em leads por telefone e pode ser NULL. Só retorna a linha da resposta se a instrução inteira concluir. O antigo escritor separado Salvar mensagem foi removido para não duplicar o histórico.

Se qualquer um dos três registros for rejeitado pelo banco, nenhum deles fica gravado por essa operação; a entrada user recebida anteriormente e os registros de outros telefones permanecem intactos. Os testes JDBC também repetem a operação SQL depois de uma falha confirmada/rollback, sem reenviar mensagem externa. Isso não implementa retry automático no workflow.

A transação cobre somente a persistência posterior ao envio. Evolution/WhatsApp e a entrada user já gravada estão fora dela. Um envio bem-sucedido seguido de erro no banco ainda pode deixar a mensagem externa sem histórico local. Resultado incerto por perda de conexão não autoriza reprocessamento automático. Deduplicação por message_id, correlação de resposta/tentativa, reconciliação e política de recuperação continuam pendentes. A unicidade do ID de entrada não impede nova resposta ao mesmo evento. Não há execução real de n8n nos testes; o adaptador fornece referência fictícia ao filtro e PostgreSQL 16 é descartável.

## Pausa do bot durante a espera
Verificar última mensagem consulta o bot_ativo atual em leads_whatsapp para o telefone de entrada, depois da espera. If usa bot_ativo_atual, em vez da cópia retornada por Criar ou Atualizar Lead antes dos 10 segundos. Exige booleanos true para estado atual e última mensagem, com tipos estritos; lead ausente ou bot_ativo NULL resulta em false. Reativação confirmada antes da consulta também é observada. A leitura não modifica leads ou histórico.

O estado é o observado pela consulta naquele momento: uma pausa posterior, durante contexto/IA/envio, ainda pode ocorrer depois dessa checagem. Não é trava sobre o atendimento nem cancela um envio já iniciado. Os testes executam as consultas reais em PostgreSQL descartável e inspecionam o gate exportado, sem executar Wait, IF ou runtime n8n, atendimento humano real ou WhatsApp. A próxima proteção desse fluxo é verificar novamente próximo ao envio; deduplicação/reconciliação continua pendente.

## Reautorização próxima ao envio
Após Validador final e antes de Enviar mensagem, Autorizar envio atual relê o lead e a última entrada role=user do telefone original do filtro. Só devolve uma linha com autorizado=true e dados_envio quando o bot está ativo e o ID ainda é o mais recente. Sem ID mantém o fallback por texto; não é deduplicação. Lead ausente/NULL/pausado, entrada substituída ou histórico ausente produz zero linhas. O nó não emite dados vazios nem continua em falha; configure sua credencial Postgres como nos demais nós SQL ao importar.

O JSON da resposta é preservado, inclusive metadados, e numero é definido pelo telefone canônico da entrada. Enviar mensagem exige autorizado booleano true e dados_envio objeto; itens planos, strings true ou payload ausente/array não tentam HTTP. O retorno do remetente continua plano para o gate de confirmação e persistência existentes. Não há envio ou gravação na consulta de autorização.

A leitura reduz a janela durante contexto/IA, mas não torna a checagem e a chamada HTTP atômicas: mudança posterior ao SELECT ou envio já iniciado ainda não é cancelado. Não bloqueia execuções duplicadas do mesmo ID, nem reconcilia resultado incerto. Testes JDBC usam PostgreSQL descartável e passam sua linha real ao código do remetente com HTTP simulado; não executam runtime/item linking n8n ou Evolution/WhatsApp reais.

## Correlação da resposta com a entrada
Autorizar envio atual também inclui mensagem_origem_id com o ID interno da última entrada user autorizada. Esse valor, obtido no banco, substitui qualquer sugestão desse campo no payload e acompanha a resposta pelo remetente até Salvar resposta Bot. A gravação associa somente entrada user do mesmo telefone; metadado ausente/inválido, ID inexistente, outro telefone ou role assistant deixam o vínculo NULL por compatibilidade. O fluxo normal transporta o ID numérico produzido pela consulta. Não usa o message_id externo da resposta nem tenta inferir vínculos históricos.

A coluna opcional mensagem_origem_id tem FK para mensagens_whatsapp(id) e índice de consulta não exclusivo. Registros antigos permanecem NULL. Excluir a entrada deixa o vínculo NULL, preservando a resposta e o histórico final. Isso permite localizar a entrada de uma resposta confirmada sem misturar conversas. O bloqueio sequencial descrito abaixo usa esse vínculo; ele não registra uma tentativa antes do HTTP nem reconcilia envio sem resultado local.

Para bancos existentes a migração é explícita, transacional e repetível no schema anterior conhecido; os testes emulam esse schema removendo somente a nova coluna de um banco descartável, mantêm registros legados e aplicam o arquivo duas vezes. Nenhuma migração foi aplicada em produção. Consultas/configurações personalizadas ou outras versões de schema exigem revisão própria antes de uso.

## Entrada com resposta já vinculada
Antes do remetente, Autorizar envio atual também exige ausência de resposta assistant do mesmo telefone vinculada à última entrada user. Se essa resposta já foi gravada, o SQL retorna zero linhas, sem forçar saída, impedindo nova autorização sequencial da entrada. Respostas sem vínculo, de outra entrada/telefone e registros user não causam esse bloqueio. Usa o índice e a coluna da migração 002, que continua necessária em bancos existentes antes de importar o workflow.

Isso não é exclusão mútua: duas autorizações simultâneas antes da persistência podem passar. Envio externo sem registro local ou de resultado incerto continua exigindo reconciliação, sem retry automático. Não infere vínculos antigos NULL nem comprova entrega/leitura WhatsApp. A regressão JDBC executa SQL real em PostgreSQL descartável; HTTP do remetente é simulado, sem runtime n8n ou integrações reais.

## Limite do fallback textual sem ID
Verificar última mensagem e Autorizar envio atual só usam a comparação textual quando a entrada está sem ID externo e a última mensagem user no banco também tem message_id NULL. Uma execução sem ID não pode assumir uma entrada identificada posterior apenas por repetir o texto. Entradas com ID continuam comparadas pela identidade externa; o escritor mantém a conversão existente de vazio para NULL.

Uma nova entrada sem ID, de texto igual a outra já respondida, continua elegível pelo próprio registro, sem ser descartada por texto. Após gravar resposta vinculada, aplica-se o bloqueio sequencial anterior. Ainda falta transportar a identidade interna desde a gravação para distinguir execuções de duas entradas ambas sem ID e de texto igual; não há garantia concorrente ou reconciliação de envio incerto. Testes SQL/JDBC são isolados, sem runtime n8n ou mensagens externas.

## Identidade interna da entrada ao longo da execução
Salvar mensagem do cliente retorna entrada_id real com os metadados. Reenvio com ID externo só reutiliza uma linha user do mesmo telefone e texto; colisão incompatível produz zero itens. Cada entrada sem ID externo recebe um registro/ID interno próprio, sem deduplicação por texto. O escritor não força saída nem continua em erro/faz retry. Conflito concorrente ainda invisível ao snapshot pode produzir zero itens, interrompendo esse caminho.

Verificar última mensagem recebe/transporta essa identidade. Autorizar envio atual relê entrada_id diretamente da saída original de Salvar mensagem do cliente e exige que ainda corresponda à última user, além dos critérios anteriores. Payload de resposta não pode trocar a identidade. Com isso uma execução antiga não assume uma nova entrada anônima de texto igual. ID informado inválido recusa; ausência/NULL conserva compatibilidade de execução legada, sem backfill. Nenhuma migração adicional.

Isso identifica a entrada, não reserva a tentativa de envio: autorizações simultâneas ainda podem passar antes da persistência. Estado durável/reconciliação de resultado externo incerto continuam pendentes. SQL real é testado em PostgreSQL descartável; referência ao escritor usa fixture nomeada da linha JDBC. Runtime/item linking/nós n8n e integrações externas não foram executados, HTTP é simulado.

## Links da resposta sem substituição em cascata
Validador final preserva links com autoridade exatamente suaempresa.com.br ou www.suaempresa.com.br, inclusive HTTP(S), caminho, query e fragmento. O domínio é o placeholder já configurado neste projeto. URLs explícitas de outra autoridade e alternativas conhecidas viram www.suaempresa.com.br em uma única passagem, sem reprocessar o endereço inserido. Pontuação final fica fora da substituição. Revalidar a resposta não duplica www nem .br.

Domínio em credencial, host com sufixo/subdomínio, caminho ou query não torna a URL oficial. Porta explícita também usa substituição. A regra reconhece HTTP(S)/www e alternativas já tratadas, não todos os esquemas ou domínios soltos. Demais políticas/limites do validador permanecem. Testes Java executam o Code exportado em adaptador isolado e transportam sua saída ao remetente com HTTP simulado; não validam site, rede ou runtime n8n.

## Nome do cliente tratado como texto literal
Limpar resposta final escapa o primeiro nome de pushName ou cliente.nome antes de construir as duas expressões de remoção de saudação repetida. Parênteses, colchetes, ponto, + e outros metacaracteres não podem alterar a expressão nem causar exceção. A remoção exige limite após o nome; Ana não remove parte de Anabela. A mensagem padrão existente é aplicada após essa etapa para impedir resposta vazia quando só o nome foi removido.

Fonte do nome, demais regras de limpeza, metadados e limites continuam. Testes Java executam limpeza/validação exportadas e transportam a saída ao remetente com autorização fictícia/HTTP simulado, sem runtime n8n ou mensagem externa.

## Tipo textual obrigatório na resposta
Limpar resposta final, Validador final e Enviar mensagem exigem textoResposta string antes de processar. Objeto/array/número/booleano/null não é convertido em texto: retorna zero itens e não tenta envio. Ausência/string vazia mantêm a recusa existente; strings continuam seguindo as regras de limpeza, fallback e limites já presentes.

Chamar IA verifica o tipo de response.content[0].text antes de replace; tipo incompatível gera Resposta da IA sem texto válido, sem resposta inventada/retry. Erros HTTP existentes continuam propagados. A sequência é testada pelos Code exportados com IA/HTTP/autorização simulados, chave fictícia e nenhum .env; não é integração real ou execução n8n.

## Links na resposta da IA antes da limpeza final
Chamar IA usa a mesma regra de normalização em uma passagem do Validador final. Um link oficial com caminho/query/fragmento não é mais reduzido ao site base antes das etapas seguintes. URLs explícitas de outra autoridade e alternativas conhecidas usam o site já configurado uma vez, sem cascata; pontuação é preservada. Prompts, contexto, modelo e demais transformações/limites de texto continuam.

A regressão de links acompanha os Code da IA até o remetente, com e sem histórico, mantendo os testes diretos anteriores. IA, autorização e HTTP são fixtures explícitas: não executa runtime/item linking n8n ou serviços/site reais. Domínio continua sendo o placeholder existente, sem migração/dados alterados.

## URLs protegidas das regras de Markdown e tom
Os quatro Code de resposta protegem temporariamente as URLs reconhecidas enquanto aplicam Markdown/tom, preservando _, * e palavras como top dentro de caminho/query/fragmento. Controles são removidos antes de proteger; marcadores usam prefixo sem colisão com texto/metadados. URLs são restauradas antes da validação de domínio e dos limites existentes, sem marcadores novos no corpo enviado.

Texto fora da URL continua normalizado; Markdown externo ao link é removido. A proteção não autoriza domínio externo nem evita limite de tamanho. Reconhecimento continua restrito aos formatos já tratados, sem parser universal de URI/Markdown. Regressões conferem essas propriedades pelos Code exportados e remetente simulado, sem runtime n8n/serviços reais.

## Corte por tamanho mantém URLs atômicas
Nos limitadores da IA, limpeza e validação, uma URL individual maior que o orçamento usa o site configurado. Se o limite atravessar outra URL, o trecho termina antes dela, omitindo-a inteira. Pontuação interna de URL não é fim de frase; o corte também não divide pares UTF-16. Links que terminam exatamente no limite são preservados.

Orçamentos anteriores continuam: IA 650, limpeza 650/1200 e validador 750/1200 conforme tipo. Texto curto/metadados e políticas restantes mantidos; o remetente não ganhou limite novo. Reconhecimento é o existente, sem parser universal de URI. Regressões executam Code exportado e envio simulado, sem runtime n8n ou serviços reais.

## Confirmação mínima da resposta da Evolution
Enviar mensagem só retorna enviado=true quando recebe objeto com key.id string não vazia e sem erro explícito no corpo. Resposta vazia/incompatível recebe enviado=false e resultadoEnvio=indeterminado, preservando corpo para inspeção. O gate de persistência continua exigindo true estrito. Uma única tentativa; sem retry.

Critério conferido no canal Baileys da Evolution 2.3.7 do compose, fonte primária fixada no commit cd800f2976e1e5b682fbf86a01ee4d85ae61f370: https://github.com/evolution-foundation/evolution-api/blob/cd800f2976e1e5b682fbf86a01ee4d85ae61f370/src/api/integrations/channel/whatsapp/whatsapp.baileys.service.ts#L4652. Identificação do recibo não comprova entrega/leitura; resultado incompatível não comprova que nada foi enviado. Reconciliar antes de qualquer reenvio. Testes usam HTTP simulado e contrato estrutural do gate, sem serviço real ou runtime n8n.

## ID externo da resposta no histórico
Salvar resposta Bot grava response.key.id em mensagens_whatsapp.message_id quando recebe string não vazia, preservando valor e escape. O ID interno mensagem_origem_id continua ligando a entrada user; os campos têm papéis distintos. Ausência/incompatibilidade/vazio preserva NULL para legado, sem backfill ou ID inventado.

A constraint unique existente permanece. Colisão incompatível ou registro legado sem vínculo explícito rejeita toda a instrução, sem sobrescrever registro nem deixar resposta/histórico parcial. A reapresentação sequencial compatível descrita abaixo reutiliza somente o conjunto comprovado. Erro de banco após envio requer inspeção/reconciliação. Regressões usam SQL real em PostgreSQL descartável e saída do remetente com HTTP simulado, sem runtime n8n/serviço real.


## QA-BIA-022 — Reapresentação sequencial da persistência confirmada

Antes, reapresentar ao escritor o mesmo recibo já gravado gerava SQLSTATE 23505. Agora, novas respostas com recibo também gravam atomicamente o vínculo explícito entre assistant e seu par de histórico entrada/saída em vinculos_historico_resposta. A consulta retorna a resposta existente com persistencia_reutilizada=true somente se recibo, telefone, nome, texto, origem user e os conteúdos/direções do par coincidirem. Uma gravação nova retorna false. Não chama o remetente novamente nem cria/atualiza linhas nessa reutilização.

Banco novo recebe a tabela no inicializador. Em banco existente, revisar/testar em cópia isolada a migração 003-vinculos-historico-resposta.sql após 002 e antes de importar o workflow. Não recriar volume. A migração é repetível no schema anterior conhecido e não associa registros legados por aproximação. Sem vínculo, com histórico incompleto ou payload divergente, a unicidade continua rejeitando a instrução com 23505. Excluir um registro associado remove apenas o vínculo via FK CASCADE, sem apagar os demais registros; o conjunto incompleto deixa de qualificar para reutilização. Nenhuma migração em produção.

Aceitação/regressão: dois recibos idênticos (incluindo apóstrofo) reutilizam a mesma linha e mantêm snapshot integral; seis divergências recusam sem alteração; histórico removido não é reparado por inferência; migração aplicada duas vezes preserva legado; rejeição do vínculo reverte toda a gravação. Onze casos novos, BiaHistoryTest passa a 30; total previsto 241 Java/JUnit, com 79 PostgreSQL 16/JDBC descartável. Asserções de colisão anteriores mantidas. Executar cd qa && mvn --batch-mode --no-transfer-progress test (Java 17, Node 22, Maven e Docker). Renderização local e diff conferidos; execução integral/evidência no Actions e PR #2.

Limites/backlog: reutilização sequencial do escritor, sem retry HTTP ou nova tentativa externa. Concorrência de INSERT pode continuar em 23505; não reserva envio nem garante exatamente uma vez. Resposta sem recibo/origem não ganha associação inferida. HTTP/filtro são simulados, SQL é real no banco descartável; não executa runtime/item linking/nós n8n, Evolution/WhatsApp ou IA reais. Reserva durável/reconciliação e validação n8n isolada seguem pendentes. Mesmo PR #2/fix/schema-timestamp dependente do PR #1 aberto, sem merge/force-push, nova dependência, dado/credencial real ou mensagem externa.


## Coerência da identidade no recibo

Além do ID/status, Enviar mensagem confere key.fromMe e key.remoteJid quando esses campos estão presentes. fromMe precisa ser true booleano; remoteJid precisa coincidir exatamente com numero + @s.whatsapp.net do envio. Dados incompatíveis ou NULL, outro telefone, grupo e LID deixam enviado=false/resultadoEnvio=indeterminado e mantêm o recibo em erroBody para inspeção. Não converte identidades alternativas nem repete HTTP. Campos ausentes continuam opcionais para compatibilidade com recibo mínimo; confirmação identificada não significa entrega.

A fonte Baileys fixada da Evolution preserva a chave recebida: https://github.com/evolution-foundation/evolution-api/blob/cd800f2976e1e5b682fbf86a01ee4d85ae61f370/src/api/integrations/channel/whatsapp/whatsapp.baileys.service.ts#L4652. Isso orienta a checagem local, sem afirmar execução do serviço. SQL/grafo/migrações não mudam nesta etapa; false continua terminal no gate existente. Um resultado contraditório pode acompanhar envio real já ocorrido e exige reconciliação, sem retry automático. Regressões Java usam HTTP simulado, sem runtime n8n, serviço/dado real ou garantia de entrega.


### Status do recibo de envio
Se o recibo informar status, Enviar mensagem exige um dos estados não erro conhecidos (PENDING, SERVER_ACK, DELIVERY_ACK, READ, PLAYED) ou inteiro de 1 a 5. Status nulo, de tipo incompatível ou desconhecido mantém resultado indeterminado com corpo bruto para inspeção; não reenvia automaticamente. Status ausente continua compatível com recibo mínimo identificado. Isso não comprova entrega/leitura; reservas de envio e reconciliação durável seguem pendentes.

## Diagnóstico quando o HTTP rejeita
Enviar mensagem trata também rejeições com valores primitivos e preserva response.body/error/cause presentes, incluindo valores vazios. Retorna enviado=false e resultadoEnvio=indeterminado com a identidade/corpo da tentativa, sem retry. Isso não prova que a mensagem deixou de ser aceita pelo serviço: inspecione/reconcilie antes de considerar reenvio. A validação automatizada executa o Code exportado com HTTP fictício, sem runtime n8n ou serviço real; detalhes em qa/KNOWN_ISSUES.md (QA-BIA-025).

### Entrada textual compatível com PostgreSQL
O filtro descarta eventos cujo texto extraído, nome, ID ou tipo contenha NUL (código zero), antes de consultas ou envio. Não remove o caractere para reutilizar uma identidade alterada; demais campos textuais válidos, quebras de linha/tabulação e Unicode permanecem. Não há reparo, quarentena ou retry automático. QA-BIA-026 em qa/KNOWN_ISSUES.md descreve regressões isoladas do Code e o teste PostgreSQL/JDBC descartável; não é validação do runtime n8n nem de serviços externos.

### Telefone compatível com o histórico
O filtro recusa JIDs cuja parte numérica exceda 20 caracteres, o limite já existente em mensagens.telefone. Não trunca o número nem transforma uma identidade para fazê-la caber no banco. Números de 1 a 20 antes aceitos mantêm o comportamento; isso não valida a existência de um contato WhatsApp. Eventos recusados não geram itens no filtro, sem quarentena/retry automático. Não há mudança de schema ou migração; QA-BIA-027 descreve testes isolados do Code e PostgreSQL/JDBC descartável, sem runtime n8n ou serviço real.

### Recibo com NUL no identificador
Enviar mensagem não confirma recibos cujo key.id contenha NUL, incompatível com o histórico PostgreSQL. Preserva o corpo em erroBody e retorna resultado indeterminado sem alterar o ID ou repetir a tentativa. Como a requisição já ocorreu, isso não significa que nada foi enviado: reconciliar antes de considerar reenvio. IDs sem NUL mantêm o valor literal e as validações anteriores. Regressões isoladas e limites em qa/KNOWN_ISSUES.md (QA-BIA-028); não é execução do runtime n8n ou serviço real.

### Unicode completo na entrada
O filtro também exige pares UTF-16 válidos nos campos textuais extraídos. Recusa eventos com surrogate isolado sem substituir caracteres ou alterar IDs; emojis válidos permanecem literais. Isso evita carregar escapes incompatíveis com o jsonb usado pela autorização. QA-BIA-029 documenta as regressões isoladas e o teste JDBC/PostgreSQL descartável. Não oferece reparo, quarentena ou reprocessamento automático e não comprova execução do runtime n8n.

### Unicode completo no identificador do recibo
Enviar mensagem exige pares UTF-16 completos no ID retornado, além das validações anteriores. ID incompleto fica indeterminado, com recibo original na saída para inspeção e sem resposta confirmada. Não substitui caracteres nem repete a requisição já tentada; não prova ausência de envio. Pares válidos e demais caracteres antes aceitos mantêm sua identidade literal. QA-BIA-030 documenta testes Java do Code exportado com HTTP fictício, sem runtime n8n. Reserva/reconciliação durável continuam pendentes.

## Unicode completo no texto retornado pela IA
Chamar IA recusa pares UTF-16 incompletos em content[0].text antes da limpeza/corte, com erro explícito e sem item de resposta. Não substitui caracteres nem repete HTTP. Emojis e demais pares válidos mantêm o comportamento anterior. Isso antecipa um erro de representação textual; não se afirma que a consulta jsonb de autorização anterior ao remetente aceitava texto inválido. A regra cobre o texto da IA, sem alterar respostas prontas ou metadados. Regressões em Java executam os Code com IA/HTTP/autorização fictícios, sem runtime n8n ou integração real. Critérios e pendências em ../qa/KNOWN_ISSUES.md.

## Resposta consultiva com múltiplos blocos de texto
Chamar IA reúne todos os blocos textuais retornados, em ordem e separados por uma linha vazia, antes da limpeza e do limite existente de 650 caracteres. Exige array não vazio e text string em cada bloco; type explícito precisa ser text (ausência mantém compatibilidade anterior). Bloco incompatível recusa a resposta inteira, sem enviar apenas uma parte ou repetir HTTP. Não oferece suporte a thinking/tools. QA-BIA-032 cobre o Code exportado com IA/HTTP fictícios e metadados preservados; isso não é integração real nem execução n8n. Reserva/reconciliação durável e validação n8n isolada continuam pendentes.

## Resposta interrompida por limite de geração
Chamar IA recusa stop_reason explícito max_tokens ou model_context_window_exceeded antes da limpeza e do corte. Gera erro sem resposta parcial, fallback, retry ou aumento de tokens. end_turn e formato legado sem o campo preservam o comportamento anterior; não há validação completa de todos os motivos nesta etapa. Saudações prontas continuam sem requisição IA. QA-BIA-033 cobre o Code exportado com HTTP fictício, sem runtime n8n ou serviços reais. Recuperação operacional, reserva/reconciliação durável e validação n8n isolada continuam pendentes.

## Motivo explícito de parada precisa indicar conclusão natural
Chamar IA mantém os erros específicos para os dois limites de geração e recusa qualquer outro stop_reason presente diferente de end_turn, inclusive null, vazio ou tipo inválido. Este fluxo consultivo não configura ferramentas/stop_sequences nem continua turnos pausados. A recusa acontece antes da limpeza/corte, sem item de resposta, fallback, retry ou continuação automática. O formato legado sem o campo e as saudações prontas mantêm o comportamento anterior. QA-BIA-034 documenta os testes Java do Code exportado com IA/HTTP fictícios, sem execução n8n ou integração real. Reserva/reconciliação durável, recuperação operacional e validação n8n isolada permanecem pendentes.

## Recusar saída apenas de formatação
Chamar IA confere o texto depois da limpeza e do corte. Se contém categoria Unicode Cf e sobra apenas espaço/formatação/controle (Cf/Cc), gera erro sem item consultivo, fallback ou retry. Não apaga formatação de respostas com conteúdo: emojis com ZWJ, ZWNJ e direção de texto continuam preservados. A regra não avalia toda combinação visual possível nem a qualidade da orientação. QA-BIA-035 cobre o Code exportado com IA/HTTP fictícios, sem execução n8n ou integração real. Reserva/reconciliação durável e validação n8n isolada continuam pendentes.

## Entrada sem conteúdo de atendimento (QA-BIA-036)
Filtrar e Extrair Dados não produz item quando o texto recebido contém apenas espaços, controles (Cc) e formatação Unicode (Cf). A decisão acontece antes de gravar lead/mensagem ou montar contexto. Não remove esses caracteres de texto aceito: emoji com joiner, letras com ZWNJ e texto com marcas direcionais permanecem literais, assim como nome/ID/tipo. Vale para conversation, texto estendido e legendas de imagem/vídeo, sem apagar histórico existente. Não é avaliação visual universal ou proteção concorrente; regressões/limites em ../qa/KNOWN_ISSUES.md. A suíte executa o Code isolado, sem runtime n8n ou webhook/serviços reais.


## Texto final vazio após limpeza (QA-BIA-037)
Enviar mensagem recusa o texto final composto apenas por espaços, formatação Unicode (Cf) e controles (Cc), depois da limpeza/restauração de links e antes de chamar HTTP. Usa o erro existente Texto da resposta vazio, sem item de envio/recibo/fallback/retry. Texto ou emoji com formatação permanece literal; pontuação também conta como conteúdo. Essa guarda final complementa as recusas da entrada e da IA e não presume que todas as rotas já foram validadas no runtime. Regressões Java executam o Code com HTTP/autorização fictícios, sem n8n/Evolution/WhatsApp reais. Sem remoção de histórico, alteração do grafo ou garantia exatamente uma vez; reserva durável/reconciliação e n8n isolado permanecem pendentes. Critérios em ../qa/KNOWN_ISSUES.md.


### Texto final com pares UTF-16 completos
O remetente recusa texto com unidades UTF-16 isoladas depois da limpeza/restauração de links e antes de solicitar envio. Não repara a resposta nem tenta novamente; Unicode válido, incluindo emojis e U+FFFD literal, mantém conteúdo/metadados. QA-BIA-038 tem cinco JUnit novos, 370 previstos: 48 negativos sem chamadas/itens e oito positivos completos. Sonda local executa somente Code exportado com HTTP fictício; conferir regressão integral/logs no PR #2. Não comprova n8n/item linking/WhatsApp reais, passagem desse caso por todo o grafo, entrega externa ou exatamente uma vez. Sem migração, serviços/dependências novos ou dados reais.


## Resultado do remetente pertence à tentativa atual
Enviar mensagem não reutiliza os campos de resultado de envio recebidos na entrada: enviado, resultadoEnvio, response, bodyEnviado, erroMensagem, erroStatus e erroBody são compostos para a tentativa atual. Sucesso mantém somente o recibo atual; resposta indeterminada não apresenta um recibo antigo. Demais metadados e correlação permanecem. Não apaga histórico nem autoriza repetição automática. QA-BIA-039 verifica a unidade exportada com HTTP fictício, não runtime n8n ou serviços reais; reserva/reconciliação durável continuam pendentes. Evidências/limites em ../qa/KNOWN_ISSUES.md.


## QA-BIA-040 — Destinatário inválido era reinterpretado como telefone (15/12/2026)
Reconfirmado no Code real Enviar mensagem com HTTP fictício: LID/grupo, prefixo alfabético, notação científica, array/número JSON ou mais de 20 dígitos podiam virar sequência numérica e tentar envio. É reprodução da unidade exportada; não afirma passagem desses casos pela autorização/grafo completo ou envio real. O filtro de entrada já recusa LID e grupos, mas não substitui a validação final.

Correção: valida o destinatário escolhido antes da limpeza do texto/HTTP. Aceita string com telefone formatado (dígitos, espaços, + inicial, parênteses, pontos e hífens) ou JID canônico numérico @s.whatsapp.net, com 1 a 20 dígitos após normalização. Rejeita outros domínios/LID/grupos, tipos não textuais, caracteres fora do formato e excesso de dígitos com Destinatário inválido para envio, sem fallback alternativo, truncamento, item, recibo ou retry. Ausência de destinatário conserva o erro anterior. Não valida DDI/DDD ou existência física do número; limite segue o histórico existente.

Aceitação: seis JUnit novos, 385 previstos (109 remetente e 82 PostgreSQL), mantendo os 379 casos/asserções anteriores. Cinco parametrizados cobrem 16 negativos em cada alias, incluindo recusa de primário inválido com fallback válido; um positivo cobre 30 combinações dos cinco aliases, formatação/JID e limites 1/20 com requisição e saída JSON completas, correlação e metadados preservados. Sonda local reconfirmou sete tentativas antigas e sete recusas após a correção; quatro positivos idênticos. Sintaxe de todos os Code aprovada e comparação do workflow confirma mudança apenas no Code do remetente. Resultado Java/JUnit/PostgreSQL integral e logs no Actions/PR #2.

Limites: autorização/HTTP fictícios e Java chamando Code via Node não executam runtime/nós/item linking n8n, webhook ou Evolution/WhatsApp/Anthropic reais. PostgreSQL/JDBC da suíte é real descartável. Não comprova entrega, existência do telefone ou exatamente uma vez; reserva durável/reconciliação e validação n8n isolada permanecem pendentes. Sem dados/credenciais reais, envio externo, migração, dependência/serviço novo, merge ou force-push. Branch fix/schema-timestamp → qa/test-automation, dependente do PR #1 aberto, fora da main.
