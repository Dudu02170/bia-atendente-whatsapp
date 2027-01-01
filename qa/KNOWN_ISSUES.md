# QA-BIA-001 — Inicialização bloqueada por função ausente

## Estado anterior reconfirmado
O schema cria `trigger_leads_atualizar`, mas a versão `5c3d284` não define `public.atualizar_timestamp()`. O log confirma 23/24 casos aprovados e falha na inicialização do PostgreSQL vazio; as verificações de integridade posteriores ficam bloqueadas.
Evidência: https://github.com/Dudu02170/bia-atendente-whatsapp/actions/runs/44530278157

## Correção proposta
O inicializador define a função antes do gatilho. Em cada UPDATE de `public.leads`, ela atribui o horário da transação do banco a `NEW.atualizado_em` e retorna a linha editada. Mantém o gatilho existente, os dados da edição, a criação do lead e os registros não editados.

## Critérios de aceitação
- Inicializar o SQL real em PostgreSQL 16 vazio, sem função criada artificialmente pelo teste.
- Manter os defaults e constraints originais de telefone, referência de lead e identificador de mensagem.
- Editar um lead com datas históricas fixas e verificar `atualizado_em` igual ao horário do banco na transação, mesmo se a edição fornecer uma data antiga.
- Preservar `criado_em`, cidade, status, bot ativo, outro lead e a contagem de registros.

Como testar: `cd qa && mvn --batch-mode --no-transfer-progress test`, com Java 17, Maven, Node 22 e Docker. O total vigente e o escopo estão em qa/README.md, sem skips previstos. A evidência final do GitHub Actions fica no PR da correção; não se considera validado antes de conferir o resultado.

## Continuidade e limites
A correção parte do PR #1 (`qa/test-automation`), ainda aberto; revisar a suíte primeiro e depois retargetar a correção para main. Não duplica os commits de testes.
O SQL inicializa banco novo e não é uma migração para instalações existentes. Nenhum volume ou banco real é alterado. Os testes PostgreSQL executam SQL real em containers descartáveis. Os contratos do workflow e o adaptador do filtro não executam o runtime/nós do n8n, nem integram WhatsApp, Evolution ou IA.
Próxima pendência funcional: inspecionar a prevenção de processamento duplicado no workflow e só então definir uma mudança pequena com regressão isolada. A unicidade de `message_id` no banco não comprova idempotência do fluxo inteiro.

## QA-BIA-002 — Tipos inesperados causam exceção no filtro de entrada
Reconfirmado na versão f39a2e8 com o código exportado e dados fictícios: remoteJid=123 lança TypeError em includes; conversation=123 lança TypeError em trim; messageTimestamp=invalido lança RangeError em toISOString. A validação antiga de domínio por includes também aceita um sufixo de outro domínio e pode produzir um número a partir de JID textual inválido.

Correção proposta: verificar estruturas e tipos antes dos métodos, exigir JID numérico com domínio exato e validar o Date antes de gerar ISO. Retornar array vazio em entrada malformada; preservar os quatro formatos de texto, defaults e rejeições existentes. Timestamp numérico em texto continua aceito, normalizado para número. Não altera os outros nós, conexões ou parâmetros do workflow.

Critérios Java: 23 entradas malformadas devem retornar zero itens sem erro de execução; o timestamp textual deve manter instante e mensagem esperados; os 14 cenários anteriores devem continuar ativos. A suíte completa tem 49 casos: 38 de filtro isolado, 9 estruturais e 2 PostgreSQL reais em containers descartáveis.

Evidência local: 23/23 descartadas após correção, contra 16 casos que falhavam ou eram aceitos indevidamente antes; quatro formatos válidos e timestamp textual preservados. Os resultados Java/SQL finais ficam no PR #2, cuja branch já contém a correção de QA-BIA-001.

Limites: executar o código do nó em processo Node chamado pelo JUnit não executa o runtime/nós/conexões n8n, webhook HTTP, Evolution, IA ou WhatsApp. Não valida existência do número nem idempotência do workflow. Eventos sem messageId mantêm o comportamento anterior; antes de implementar prevenção de duplicidade, inspecionar como o identificador é gravado e usado nos nós de SQL/roteamento, com regressão e serviços isolados. Nenhum dado real é modificado.

## QA-BIA-003 — Papel incompatível bloqueia a verificação da última mensagem
Inspeção em 21/11/2026, versão 89ef5a5: Salvar mensagem do cliente insere role=user; Verificar última mensagem filtra role=cliente. Assim, mesmo a última entrada gravada não é encontrada e eh_ultima_mensagem fica falso. Correção: selecionar role=user, sem mudar os gates ou as conexões.

Aceitação: a última entrada do telefone deve produzir true, ignorando mensagens posteriores assistant e de outro telefone; ID antigo/desconhecido e telefone sem histórico devem produzir false; fallback textual sem ID mantém o comportamento anterior. Preservar os campos usados pelos próximos nós e não modificar o histórico. Os sete cenários Java executam as consultas reais exportadas em PostgreSQL 16 descartável, com adaptador mínimo de expressões $json. Total após essa etapa: 56 testes; evidência final no PR #2/Actions, sem alegar execução do n8n.

Entregue nesta etapa: correção da consulta e regressão do agrupamento por última entrada. Próxima pendência: impedir que eventos duplicados prossigam após o INSERT, hoje seguido por SELECT incondicional. A constraint unique não garante idempotência do fluxo; definir recuperação de falhas antes de implementar esse controle. Também permanecem fora do escopo validação de integrações externas e demais consultas de saída. Como testar: cd qa && mvn --batch-mode --no-transfer-progress test, com Java 17, Node 22 e Docker.

## QA-BIA-004 — ID/tipo com apóstrofo geram SQL inválido
Reconfirmado em d7eace4 com renderização isolada da consulta real: messageId=qa'id gera 'qa'id'::text; tipoMensagem=tipo'QA gera 'tipo'QA'::text. Os dois campos são aceitos como texto pelo filtro. A falha está em Criar ou Atualizar Lead e Salvar mensagem do cliente, incluindo as colunas SELECT de saída.

Entregue: escape dos apóstrofos desses dois campos, seguindo a convenção já usada para nome/mensagem, sem apagar ou normalizar os valores. Critérios: persistir/retornar ID e tipo exatamente iguais, com apóstrofos simples/repetidos; preservar nome, texto, outros telefones, unicidade do ID e NULL para ID vazio. Quatro cenários Java adicionais executam as consultas reais em PostgreSQL descartável. Total após essa etapa: 60 testes (38 de filtro, 9 estruturais e 13 PostgreSQL). Evidência final no PR #2/Actions. Não se alega execução de n8n nem auditoria das outras consultas.

Continuidade: esta correção remove um bloqueio da gravação necessária ao controle por message_id; a deduplicação ponta a ponta continua pendente. Antes de descartar eventos repetidos no roteamento, definir como retomar uma execução que gravou a entrada mas falhou antes do envio. Os serviços externos e demais consultas de saída continuam fora da validação desta etapa. Como testar: cd qa && mvn --batch-mode --no-transfer-progress test, com Java 17, Node 22 e Docker.

## QA-BIA-005 — Tentativa malsucedida era encaminhada como resposta enviada
Reconfirmado em e5837fb: o código real de Enviar mensagem retorna enviado=false ao capturar exceção HTTP, enquanto a conexão aponta diretamente para Salvar resposta Bot, que grava role=assistant sem checar o sinal. O caso local de HTTP 503 simulado reproduz esse retorno false; a inspeção do grafo confirma o caminho indevido. Não houve envio externo.

Entregue: gate Envio confirmado (IF booleano estrito) entre envio e persistência. Só true alcança Salvar resposta Bot e o histórico final; false termina sem nova tentativa ou gravação de resposta. Mantém código do remetente, SQL, gates anteriores, dados de entrada e caminho de sucesso subsequente. O erro continua disponível na saída do remetente da execução; não há alerta externo ou confirmação de entrega/leitura.

Aceitação: manter os 60 testes anteriores; acrescentar seis testes Java do remetente exportado com HTTP simulado (sucesso/503/timeout/sem texto/sem número/texto vazio) e dois contratos do grafo (condição estrita, ramos e ausência de bypass). Total após essa etapa: 68 testes: 38 filtro, 6 remetente isolado, 11 estruturais e 13 PostgreSQL real descartável. Os testes do remetente não enviam HTTP; contratos não executam n8n. Como testar: cd qa && mvn --batch-mode --no-transfer-progress test, com Java 17, Node 22 e Docker. Evidência final no PR #2/Actions.

A pendência de mapeamento/escape do nó final foi tratada em QA-BIA-006. A execução completa do runtime e a recuperação de falhas continuam pendentes; INSERT com ON CONFLICT e SELECT incondicional ainda não garantem idempotência.

## QA-BIA-006 — Campos ausentes e escape incorreto no histórico final
Reconfirmado em 23151d2: Salvar resposta Bot usa RETURNING * em mensagens_whatsapp (telefone/mensagem); Salvar mensagem espera numero/textoResposta. Com uma entrada fictícia no formato real do retorno, a renderização produz telefone/resposta undefined. Também faltava escape de apóstrofos nos textos recebidos/enviados.

Entregue: a consulta final consome telefone/mensagem, mantém a mensagem recebida pela referência ao filtro, escapa os textos e usa um único INSERT com duas linhas. lead_id continua buscado em leads pelo telefone, sem confundir o ID de mensagens_whatsapp ou leads_whatsapp com a FK. Não cria lead real ou migração; ausência mantém NULL, como permitido antes.

Aceitação: usar a linha JDBC real de Salvar resposta Bot como entrada, sem fabricar numero/textoResposta; persistir exatamente duas direções/conteúdos com telefone correto, incluindo apóstrofos/quebras; preservar outro histórico e associação correta de lead presente/ausente; rejeição da segunda linha não pode deixar só a primeira. Quatro cenários Java/PostgreSQL real descartável, incluindo CHECK de falha apenas no teste. Total vigente: 72 testes (11 estruturais, 38 filtro, 6 remetente com HTTP simulado e 17 PostgreSQL). Execução: cd qa && mvn --batch-mode --no-transfer-progress test (Java 17, Node 22 e Docker). Evidência final no PR #2/Actions.

Limites: o adaptador fornece referência fictícia ao filtro, sem runtime n8n/item linking. A transação é somente da instrução final, não dos nós distintos nem do envio externo: o registro assistant anterior permanece se o histórico final falhar, explicitamente testado. Não há deduplicação de execuções, retry automático ou comprovação de entrega WhatsApp. Próxima etapa: definir recuperação desse estado parcial e de um envio com resultado incerto antes de descartar reprocessamentos por message_id. Não se alega integração ponta a ponta.

## QA-BIA-007 — Persistência parcial entre resposta e histórico final
Reconfirmado em cb2bf04: após Envio confirmado, Salvar resposta Bot inseria assistant e retornava sua linha; Salvar mensagem fazia outro comando para o par entrada/saída. Se o segundo comando fosse rejeitado, o assistant permanecia. O teste de QA-BIA-006 documentava explicitamente esse comportamento. Descartar reprocessamentos só pela presença do ID de entrada sem tratar essa etapa perderia a capacidade de recuperação.

Entrega: Salvar resposta Bot usa CTEs em uma única instrução para inserir assistant, procurar o lead em leads e inserir as duas linhas finais. O retorno continua sendo a linha real de mensagens_whatsapp, sem campos fabricados. O nó separado Salvar mensagem e sua aresta foram removidos; o gate estrito Envio confirmado continua obrigatório, com false terminal. Nenhuma tabela/constraint/credencial foi alterada, nem inicializador transformado em migração.

Aceitação: sucesso preserva textos/metadados da resposta, entrada com apóstrofos/quebras, telefone, vínculo correto ou NULL e outro histórico. Rejeição em assistant, entrada ou saída reverte os três registros dessa instrução; mantém a entrada user previamente recebida e os registros de outro telefone. Após falha SQL confirmada, executar só a operação de persistência depois de remover a rejeição grava exatamente um assistant e duas linhas de histórico. Não envia nem repete envio externo. Falha no envio continua sem alcançar persistência.

Regressão vigente: 74 Java/JUnit (72 anteriores adaptados ao único escritor, mais dois pontos de falha). BiaHistoryTest tem seis casos PostgreSQL 16 reais em container descartável; o contrato estrutural exige terminal no escritor unificado e ausência do antigo escritor. As verificações anteriores de dados e par atômico são mantidas e ampliadas; a expectativa antiga de um assistant parcial passa a zero, por ser o comportamento corrigido. Adaptador de expressões usa fixture local do filtro; não é execução n8n, item linking, HTTP webhook, IA, Evolution ou WhatsApp.

Limites e continuidade: atomicidade cobre somente a instrução PostgreSQL posterior ao envio, não o envio externo nem a entrada anterior. Não há retry automático, correlação de tentativas, reconciliação ou garantia exatamente uma vez. Perda de conexão com resultado de commit incerto e envio bem-sucedido sem histórico local ainda exigem política de recuperação antes de bloquear reprocessamentos. Próxima etapa: definir identificação/estado durável da tentativa e reconciliação sem repetir envio de resultado incerto; só então deduplicar execuções. Nenhum dado real/volume de produção ou mensagem externa foi usado. Mesma branch fix/schema-timestamp, dependente do PR #1 ainda aberto; sem merge automático/force-push ou duplicação da suíte. Como testar: cd qa && mvn --batch-mode --no-transfer-progress test (Java 17, Node 22, Maven e Docker); evidência final no Actions/PR #2.

## QA-BIA-008 — Pausa durante Wait não era observada pelo gate
Reconfirmado por inspeção em d777f07: Wait aguarda 10 segundos antes de Verificar última mensagem, mas If consultava $('Criar ou Atualizar Lead').first().json.bot_ativo, capturado antes da espera. A verificação SQL não relia o estado do lead. Uma pausa confirmada no banco durante essa janela não era refletida nessa decisão; a configuração também usava validação frouxa de tipos.

Entrega: a consulta após Wait inclui bot_ativo_atual obtido de leads_whatsapp pelo telefone da entrada, com false para lead ausente ou NULL. If passa a exigir esse booleano e eh_ultima_mensagem como true com validação estrita. Mantém a última mensagem/role=user, comparação por ID/fallback, metadados, consultas de escrita, schema, demais nós/conexões e gate de envio confirmado. Não ativa/desativa leads automaticamente ou cria interface/serviço de atendimento humano.

Aceitação: pausa confirmada entre criação/atualização e verificação resulta em false apesar da captura anterior true; reativação resulta em true apesar da captura anterior false. Ativo mantido permanece true. NULL ou lead excluído resulta em false, mesmo com outro telefone ativo. A última mensagem continua reconhecida e a consulta não modifica nenhum lead ou mensagem.

Cinco novos Java/JDBC, total vigente 79 (11 contratos, 38 filtro, 6 remetente com HTTP simulado e 24 cenários PostgreSQL). Executam a consulta real de lead, capturam sua linha/estado, fazem alteração administrativa fictícia no PostgreSQL 16 descartável e executam a consulta real de verificação, sem sleeps. Conferem booleanos nativos, ID/texto/JID/telefone e snapshots completos de leads/histórico. O contrato do grafo exige Wait → consulta → If e os dois booleanos estritos, sem referência ao estado antigo. Não executa motor de expressões/IF/Wait/item linking n8n nem integra IA/Evolution/WhatsApp.

Limites: o estado é o snapshot da consulta. Mudanças posteriores durante contexto/IA/envio não são bloqueadas por esta checagem, que não é trava nem cancelamento de envio iniciado. Próxima proteção: reler o estado próximo ao envio; permanecem deduplicação, correlação de tentativas e reconciliação de resultado incerto. Sem novo serviço/dependência, dado/credencial real ou envio externo. Mesma branch fix/schema-timestamp e dependência do PR #1 aberto, sem merge/force-push ou suíte duplicada. Como testar: cd qa && mvn --batch-mode --no-transfer-progress test (Java 17/Node 22/Maven/Docker); resultado e JUnit no Actions/PR #2.

## QA-BIA-009 — Pausa ou nova entrada durante geração da resposta
Reconfirmado em 3f79efa: a checagem após Wait antecede contexto/IA/validação. Pausa ou nova mensagem confirmada depois dessa consulta não era relida antes de chamar o remetente. Validador final ligava diretamente a Enviar mensagem.

Entrega: novo nó SQL Autorizar envio atual entre validador e remetente. Consulta bot_ativo e última role=user pelo telefone original do filtro, comparando ID (fallback textual existente se ausente). Só retorna autorizado=true booleano e dados_envio JSON quando ambas as condições passam. Lead ausente/NULL/pausado, última entrada diferente ou histórico ausente não gera item. O nó não força item vazio, continua em erro ou faz retry. Enviar mensagem recusa envelope não autorizado/malformado antes do HTTP, usa os dados internos e retorna o formato plano anterior, mantendo gate Envio confirmado/persistência atômica. O destinatário numero é fixado no telefone canônico do filtro; demais campos/metadados da resposta são preservados. Nenhum schema, credencial, tabela ou serviço novo.

Aceitação: depois de o gate inicial aprovar, pausa/nova mensagem com ID distinto (mesmo texto)/exclusão/NULL/histórico ausente devem impedir autorização final. Estado atual e legado sem ID com texto atual permitem; texto legado antigo recusa. A consulta é somente leitura e não mistura outro telefone ativo. JSON preserva caracteres e tipos/metadados; telefone divergente do payload de resposta não muda o destinatário canônico. Sem autorização booleana estrita/objeto válido o remetente não chama HTTP.

Regressão vigente: 92 Java/JUnit (11 contratos, 38 filtro, 11 remetente com HTTP simulado, 32 PostgreSQL). Oito cenários novos executam SQL real e passam a linha JDBC ao código real do remetente com stub HTTP, conferindo chamadas/resultado e snapshots completos. Cinco negativos novos do remetente mantêm ausência de HTTP em envelopes inválidos. As seis asserções/casos anteriores do remetente são mantidos sob o novo contrato de envelope. Contrato do grafo mantém validador obrigatório e inclui autorização obrigatória no caminho de envio. Não executa runtime n8n, item linking, nós/conexões/Wait/IF, webhook ou IA/Evolution/WhatsApp reais.

Limites: nova leitura não é transação com HTTP ou cancelamento de envio iniciado; pausa/nova entrada após o SELECT pode ocorrer antes da chamada. Não garante exatamente uma vez, deduplicação de execuções, reconciliação ou retry seguro de resultado incerto. Sem ID conserva fallback textual, com as mesmas limitações. Próxima etapa: identidade/estado durável da tentativa e política de reconciliação antes de bloquear reprocessamentos. Mesma branch fix/schema-timestamp e dependência do PR #1 aberto; sem merge/force-push ou suíte duplicada. Como testar: cd qa && mvn --batch-mode --no-transfer-progress test (Java 17/Node 22/Maven/Docker); evidência final no Actions/PR #2. Dados/credenciais fictícios, bancos descartáveis e nenhum envio externo.

## QA-BIA-010 — Resposta confirmada não identificava a entrada de origem
Reconfirmado em e625f91: a autorização encontra a última linha user, mas só devolvia o JSON da resposta e telefone canônico; o assistant era gravado com message_id NULL e sem referência à entrada. Não era possível consultar diretamente qual entrada produziu aquela resposta, dificultando reconciliação. A unicidade do ID externo de entrada continua sem impedir execução duplicada.

Entrega: mensagem_origem_id integer opcional em mensagens_whatsapp, FK para a própria tabela com ON DELETE SET NULL e índice não exclusivo. Inicializador novo inclui a coluna. Migração explícita sql/migrations/002-resposta-origem.sql preserva registros/IDs/metadados existentes, não reinicia sequência e pode ser reaplicada no schema conhecido. Não faz backfill/inferência; registros antigos permanecem NULL. Bancos existentes precisam da migração revisada antes do workflow atualizado; não foi executada em volume real.

Autorizar envio atual inclui o ID user real da última entrada autorizada, substituindo valor sugerido no payload. O remetente o preserva no resultado plano. Salvar resposta Bot aceita vínculo numérico válido somente quando a origem existe, é user e tem o mesmo telefone. Origem ausente/incompatível/inexistente ou de outro telefone/role mantém NULL para compatibilidade. Os três registros finais continuam atômicos; não altera conteúdo, IDs externos, telefones ou dados antigos para fabricar correlação.

Aceitação: sucesso normal e legado sem ID transportam o ID interno correto da autorização até a persistência; metadados/JSON são preservados. SQL não liga resposta a outro telefone ou assistant. Migração aplicada duas vezes mantém todos os campos antigos e deixa vínculos históricos NULL; novas respostas podem ser correlacionadas. FK rejeita referência inexistente; excluir a entrada não apaga a resposta nem histórico final, apenas zera o vínculo.

Regressão vigente: 99 Java/JUnit (11 contratos, 38 filtro, 11 remetente com HTTP simulado e 39 PostgreSQL). Sete novos casos de correlação/migração/integridade; oito existentes de autorização ampliados para passar linha JDBC real ao remetente simulado e seu resultado à persistência SQL real. Os 13 cenários de histórico mantêm rollback e preservação anteriores. Migração emulada sobre schema anterior conhecido no container; não testa todas as customizações de banco existentes. Não executa runtime n8n, item linking, webhook/IA/Evolution/WhatsApp reais; nenhum envio ou dado/credencial real.

Limites/continuidade: é correlação de resposta gravada após envio, não identidade/reserva durável de tentativa antes do HTTP. Não garante exatamente uma vez, deduplicação, reconciliação automática ou retry seguro de resultado incerto. Índice é não exclusivo e respostas antigas sem vínculo permanecem consultáveis. A FK garante existência; a restrição de role/telefone é aplicada pela consulta do workflow. Próxima etapa: estado durável da tentativa e política de reconciliação antes de bloquear reprocessamentos. Mesma branch fix/schema-timestamp e dependência do PR #1 aberto; sem merge/force-push ou suíte duplicada. Como testar: cd qa && mvn --batch-mode --no-transfer-progress test (Java 17/Node 22/Maven/Docker); resultado e JUnit no Actions/PR #2.

## QA-BIA-011 — Entrada já respondida ainda recebia autorização
Reconfirmado no SQL de 1a1a7a4: a autorização consulta bot/última entrada, mas não consulta respostas vinculadas. Mesmo após gravar a resposta dessa entrada, a mesma consulta continua autorizando. A correlação entregue em QA-BIA-010 permite recusar esse caso confirmado, sem descartar entradas por mera existência do message_id.

Entregue: condição NOT EXISTS no nó Autorizar envio atual, limitada a mensagem_origem_id da última entrada, role assistant e telefone canônico. Não muda remetente, gate de confirmação, persistência, schema ou migração. Reusa fix/schema-timestamp e PR #2, dependente do PR #1 aberto. Nenhum merge/force-push ou duplicação da suíte.

Aceitação: após persistir resposta vinculada, nova autorização da mesma entrada retorna zero linhas e o código do remetente não tenta HTTP. Resposta de outra origem/telefone, registro user e resposta antiga NULL não bloqueiam a entrada atual. Preserva payload/transporte/rollback e consultas somente leitura. Regressão: cinco casos PostgreSQL novos e cenários autorizados anteriores ampliados com persistência seguida de nova autorização; 104 casos previstos, resultado real no Actions/PR #2. Como testar: cd qa && mvn --batch-mode --no-transfer-progress test (Java 17/Node 22/Maven/Docker).

Limites/continuidade: supressão sequencial somente quando a resposta já está registrada com vínculo. Não reserva tentativa antes do HTTP, não resolve concorrência, resposta gravada sem vínculo ou envio externo de resultado incerto/sem histórico local; não autoriza retry automático desses casos. Mantém compatibilidade dos registros legados e fallback textual. Próxima pendência: identidade/estado durável da tentativa e política explícita de reconciliação para os casos restantes. Testes usam PostgreSQL descartável, adaptador de expressões e HTTP simulado; não executam nós/item linking/runtime n8n ou integrações externas. Nenhum dado/credencial real ou envio externo.

## QA-BIA-012 — Entrada sem ID assume mensagem identificada de texto igual
Reconfirmado nas duas consultas de ea1b821: com entrada.message_id vazio, basta ultima.mensagem igual, mesmo que ultima.message_id identifique outro evento. Assim, uma execução antiga sem ID poderia passar pela espera e pela autorização final usando uma entrada posterior identificada de mesmo texto. O cenário de teste antes chamado legado positivo também usava uma linha com ID, ocultando a ambiguidade.

Entregue: restringir o fallback textual a ultima.message_id IS NULL nas duas consultas. Preserva comparação por ID quando disponível, conteúdo, bot ativo, vínculo de resposta e todos os controles já entregues. Não altera schema, escritor, grafo ou remetente. Fixture positiva de legado corrigida para representar linha sem ID; sua asserção true e as verificações de preservação continuam.

Aceitação/regressão: entrada sem ID não assume mensagem identificada do mesmo texto nas consultas após Wait e antes do envio; remetente simulado faz zero HTTP na recusa. Uma nova entrada realmente sem ID, mesmo repetindo o texto de uma entrada já respondida, continua autorizada e recebe vínculo próprio; após persistir a resposta, a mesma entrada é recusada. Quatro casos adicionais, 108 previstos no total (11 contratos, 38 filtro, 11 remetente e 48 PostgreSQL); resultado real no Actions/PR #2. Como testar: cd qa && mvn --batch-mode --no-transfer-progress test (Java 17/Node 22/Maven/Docker).

Limites/continuidade: permanece fallback por texto entre entradas ambas sem ID; capturar/transportar o ID interno exato desde a gravação é próximo passo para desambiguá-las. Reserva durável de tentativa, concorrência e reconciliação de resultado incerto continuam pendentes. Não garante exatamente uma vez, não infere vínculos históricos nem adiciona retry. Mesma branch fix/schema-timestamp e PR #2 dependente do PR #1 aberto, sem merge/force-push. PostgreSQL descartável, expressões adaptadas e HTTP simulado; não executa runtime/item linking/nós n8n ou Evolution/WhatsApp/IA reais. Nenhum dado ou credencial real.

## QA-BIA-013 — Execução sem ID externo pode assumir outra entrada anônima igual
Reconfirmado em 2050a7d: o escritor não retorna o ID interno. Duas entradas sem ID e de texto igual são indistinguíveis para as consultas; uma execução antiga pode autorizar a linha mais nova e associar sua resposta à origem errada.

Entregue: CTE INSERT/RETURNING no escritor retorna entrada_id e os metadados preservados. Reenvio com ID externo compatível reutiliza a identidade já existente; sem ID recebe identidade nova. Colisão por telefone/role/texto não retorna item. Flags explícitas impedem saída vazia forçada, continuação em erro ou retry. A verificação após Wait transporta/compara o ID; autorização final o lê da saída original do escritor, sem confiar em sugestão da resposta. Identidade informada inválida ou substituída recusa sem fallback; campo ausente/NULL preserva legado. Não altera schema/migração nem dados antigos.

Aceitação: cada entrada sem ID tem identidade própria; após nova entrada igual, execução anterior recusa antes do envio, inclusive depois de já aprovada após Wait. Nova entrada continua autorizada, seu ID acompanha remetente/persistência e resposta gravada impede repetição. IDs incompatíveis/colisões não assumem outra linha; metadados/controles anteriores e snapshots são preservados. Quatorze casos PostgreSQL adicionais, 122 previstos (11 contratos, 38 filtro, 11 remetente simulado, 62 PostgreSQL); evidência real no Actions/PR #2. Executar cd qa && mvn --batch-mode --no-transfer-progress test (Java 17/Node 22/Maven/Docker).

Limites/backlog: nó/expressão/item linking n8n não executados; fixtures nomeadas vêm de saídas reais JDBC, HTTP é simulado. Banco descartável, sem dado/credencial real ou mensagem externa. Concorrência não é reservada: duas autorizações da mesma entrada ainda podem passar antes da resposta ser gravada. Conflito concorrente de INSERT ainda invisível ao snapshot pode retornar zero itens; falha fechada, sem retry automático. Resultado externo incerto e envio sem histórico local exigem estado durável/reconciliação. Legado sem campo conserva fallback textual limitado, não ganha identidade inferida. Mesma branch/PR #2 dependente do PR #1 aberto; sem merge ou force-push. Próxima entrega: reserva durável de tentativa e recuperação explícita de resultado incerto, sem repetir envio automaticamente.

## QA-BIA-014 — Link oficial corrompido por substituições em cascata
Reprodução real local em 0583d8a, sem rede: Acesse www.suaempresa.com.br resultava em Acesse www.www.suaempresa.com.br.br; https://www.suaempresa.com.br/catalogo perdia esquema/caminho e também recebia domínio duplicado. A alternativa https://suaempresa.store produzia a mesma corrupção. A causa são substituições sobrepostas na seção de domínio do Validador final.

Entregue: substituir em uma única passagem, preservando autoridade oficial exata e seu caminho/query/fragmento. Substituições não são reprocessadas; links externos/alternativos usam somente o domínio já configurado. Checagem ancorada na autoridade recusa domínio oficial usado como subcadeia em outro host, credencial, caminho ou query. Pontuação final e parágrafos preservados. Somente essa seção do nó foi alterada; SQL, grafo, remetente, outras políticas e dados preservados.

Aceitação: links oficiais permanecem válidos após duas validações; links incorretos recebem uma única substituição; vários links, pontuação e metadados permanecem corretos. Vinte casos Java novos executam o código real via adaptador isolado e a saída no remetente simulado; 142 casos previstos no total. Todos os 20 vetores passaram localmente, incluindo revalidação/transporte; Java/PostgreSQL completos no Actions/PR #2. Executar cd qa && mvn --batch-mode --no-transfer-progress test (Java 17/Node 22/Maven/Docker).

Limites/backlog: domínio placeholder mantido, sem acesso a site/DNS/rede ou mensagens externas. Testes não executam runtime/nós/item linking n8n, nem autorização SQL nesta sequência; HTTP e autorização são fixtures explícitas. Normaliza HTTP(S)/www e alternativas conhecidas, não todos os esquemas/domínios soltos. Reserva durável de tentativa, reconciliação e validação isolada n8n continuam pendentes. Sem novo serviço/dependência, migração ou dado/credencial real. Continua no PR #2/fix/schema-timestamp dependente do PR #1 aberto, sem merge/force-push.

## QA-BIA-015 — Nome do cliente quebra ou amplia regex da resposta
Reprodução real local em 3cf6414, sem HTTP: pushName=(, ) ou * lança Invalid regular expression em Limpar resposta final. pushName=.* apaga Olá! Vamos conversar.; A.B remove AxB! por curinga. Nome Ana também podia remover o prefixo de Anabela. A mensagem padrão era aplicada antes dessa remoção, permitindo saída vazia depois.

Entregue: escape literal do primeiro nome nas duas regex, limite entre nome e pontuação/espaço/fim, e aplicação do fallback existente após a personalização. Preserva fonte pushName/cliente.nome, metadados, demais regras e limite de tamanho. Somente Limpar resposta final foi alterado; grafo, SQL, validador, remetente, schema e dados intactos.

Aceitação: nomes livres não lançam erro nem apagam texto sem o nome literal; nomes semelhantes não são confundidos; saudação repetida com nome literal continua removida; resposta só com nome usa fallback não vazio. Vinte e um casos Java novos exercitam limpeza/validação reais e remetente simulado, incluindo nome comum/legado e metadados. Total previsto 163, com os 142 anteriores mantidos; evidência integral no Actions/PR #2. Vetores locais aprovados, sem rede. Executar cd qa && mvn --batch-mode --no-transfer-progress test (Java 17/Node 22/Maven/Docker).

Limites/backlog: a sequência de Code usa adaptador, autorização fictícia e HTTP simulado; não executa runtime/nós/item linking n8n, SQL de autorização ou integrações externas. Primeiro nome continua definido pelo critério existente. Nenhum dado/credencial real ou envio externo; sem dependências/migração novas. Continua no PR #2/fix/schema-timestamp, dependente do PR #1 aberto, sem merge/force-push. Reserva durável de tentativa, reconciliação e validação n8n isolada continuam pendentes.

## QA-BIA-016 — Coerção de tipo permite resposta não textual nos nós de saída
Reprodução real local em 6e467e1: um objeto em textoResposta virou [object Object] na limpeza e no validador; o remetente isolado com autorização fictícia tentou HTTP com esse texto. Na chamada IA, objeto no campo text já falhava com textoResposta.replace is not a function. Esses são testes dos corpos exportados, não prova de que a IA malformada atravessava o runtime completo.

Entregue: tipo string obrigatório na limpeza, validador e remetente, com zero itens para tipo incompatível. Ausente/vazio mantêm recusa; string whitespace mantém comportamento existente de cada nó. Chamar IA verifica tipo antes de replace e lança erro explícito, sem fabricar fallback de um objeto. Removidas coerções String nesses quatro pontos; restante da limpeza e tratamento de falha preservado. SQL/grafo/schema/dados não mudam.

Aceitação/regressão: dez valores inválidos nos três nós posteriores não produzem item nem HTTP; cinco tipos inválidos no text da IA produzem erro explícito após uma única requisição IA simulada; quatro strings válidas seguem até o remetente, incluindo string 0, com destinatário/origem/metadados preservados. Ausente/vazio continuam sem envio. Vinte novos casos Java e 183 previstos no total. Vetores locais aprovados; evidência integral no Actions/PR #2. Executar cd qa && mvn --batch-mode --no-transfer-progress test (Java 17/Node 22/Maven/Docker).

Limites/backlog: adaptador executa corpos Code com autorização/HTTP fictícios e chave IA de teste fixa, sem .env, serviço real, mensagem externa ou dado/credencial real. Não executa runtime/nós/item linking n8n ou SQL de autorização nessa sequência; PostgreSQL da suíte permanece descartável. Não valida todos os formatos de conteúdo da IA, somente o campo consumido atualmente. Inspecionar normalização antecipada de links de Chamar IA; reserva durável, reconciliação e runtime isolado continuam pendentes. Mesmo PR #2/fix/schema-timestamp dependente do PR #1 aberto, sem merge/force-push ou dependência/serviço novo.

## QA-BIA-017 — Chamada de IA ainda remove destino específico do link
Reprodução real local em c9d5070, com HTTP simulado: https://www.suaempresa.com.br/catalogo?origem=qa#resina perde caminho/query/fragmento em Chamar IA. As etapas posteriores recebem somente o endereço base e não recuperam o destino. A normalização antecipada ainda usava substituições sobrepostas, distinta da seção do validador corrigida em QA-BIA-014.

Entregue: aplicar também em Chamar IA a normalização em uma passagem e autoridade exata já usada pelo validador. Preserva URLs oficiais e sua parte restante, substitui alternativas/URLs explícitas externas pelo site configurado uma vez e mantém pontuação. Demais regras/prompt/modelo/contexto/limites preservados; SQL, grafo, outros nós e dados não mudam.

Aceitação/evidência: os 20 casos de links anteriores mantêm suas asserções e agora verificam IA/limpeza/validador/remetente com e sem histórico, totalizando 40 sequências adicionais dentro dos mesmos testes. Cada etapa deve preservar o texto esperado, metadados e destino no corpo enviado; a requisição IA também é inspecionada. Todos os vetores locais passaram, sem rede. Suíte continua com 183 casos Java, sem inflar contagem; resultado integral no Actions/PR #2. Executar cd qa && mvn --batch-mode --no-transfer-progress test (Java 17/Node 22/Maven/Docker).

Limites/backlog: teste dos Code exportados com IA/Evolution e autorização simuladas, sem runtime/nós/item linking n8n ou autorização SQL nessa sequência. Domínio placeholder preservado; nenhum site, serviço, dado/credencial real ou mensagem externa. Demais transformações textuais e limites não foram reescritos. Pendência de normalização antecipada de QA-BIA-016 entregue; continuam reserva durável/reconciliação de tentativa e validação n8n isolada. Mesmo PR #2/fix/schema-timestamp dependente do PR #1 aberto, sem merge/force-push ou dependência nova.

## QA-BIA-018 — Limpeza de texto corrompe caminhos e parâmetros válidos
Reprodução real local em e7bf1bc: URL oficial /resina_a_b?src=qa_a_b#guia_a_b perde underscores; /top vira /ótimo após IA/limpeza/validador/remetente. A normalização da autoridade não recupera o conteúdo alterado pelas regex de Markdown/tom.

Entregue: proteção temporária das URLs reconhecidas nos quatro Code, após retirar controles e antes de transformar texto. Marcadores têm prefixo sem colisão com resposta/metadados e são restaurados antes de validar domínio/limitar tamanho. Preserva _, * e palavras de tom em links; mantém Markdown/tom no texto externo e normalização de links não oficiais. Não altera grafo, SQL, prompt, modelo, schema ou dados.

Aceitação: URLs mantêm conteúdo literal em cada etapa e no envio simulado; domínio externo continua substituído; wrappers Markdown somem sem alterar URL; texto comum continua normalizado; controles são removidos; marcador original não colide e nenhum novo marcador vaza; tamanho continua limitado após restaurar URL. Dezesseis novos casos Java, total 199 previsto, com os anteriores mantidos. 38 vetores locais curtos e dois contextos, além de limites, aprovados sem rede. Resultado integral no Actions/PR #2. Executar cd qa && mvn --batch-mode --no-transfer-progress test (Java 17/Node 22/Maven/Docker).

Limites/backlog: reconhecimento usa HTTP(S)/www e alternativas conhecidas, não todos os esquemas/sintaxes Markdown. Demais políticas textuais e limites continuam. Os Code são executados via adaptador, com IA/HTTP/autorização fictícios, sem runtime/nós/item linking n8n, serviço/site real ou mensagens externas. PostgreSQL da suíte é descartável. Mesmo PR #2/fix/schema-timestamp dependente do PR #1 aberto, sem merge/force-push ou dependências/migração novas. Continuam reserva durável/reconciliação e validação n8n isolada; nenhum dado/credencial real.

## QA-BIA-019 — Corte por tamanho envia endereço parcial
Reprodução real local em 58e33c6: URL oficial com query de 900 caracteres sai cortada nos Code de IA/limpeza/validador. Último ponto/interrogação dentro de URL completa também podia ser usado como fim de frase. slice podia deixar metade de par UTF-16 no fim.

Entregue: nos três limitadores existentes, URL individual maior que o orçamento usa site configurado; corte interno recua ao início da URL. Pontuação dentro de URLs é ignorada ao procurar fim de frase; par UTF-16 não é dividido. Orçamentos 650/750/1200 preservados, sem alterar prompt/modelo/grafo/SQL/schema/dados. URLs que não cabem no trecho mantido são omitidas inteiras; não se inventa um destino parcial.

Aceitação: fallback para URL individual grande, corte antes de URL, limites exatos de início/fim, URL completa com pontuação após posição 250, par Unicode e texto curto/metadados. Cinco contratos x nove verificações e uma sequência até remetente, seis novos casos Java, total 205 previsto; evidência real no Actions/PR #2. Vetores locais aprovados sem rede. Teste anterior de tamanho mantém asserções com URL curta seguida de texto grande; não exige URL parcial. Executar cd qa && mvn --batch-mode --no-transfer-progress test (Java 17/Node 22/Maven/Docker).

Limites/backlog: formatos de URL reconhecidos continuam restritos aos já tratados. IA/HTTP/autorização são simulados; não executa runtime/nós/item linking n8n, serviço/site real ou mensagem externa. PostgreSQL da suíte é descartável. Site default continua placeholder e metadados preservados; sem dependência/migração ou dado/credencial real. Mesmo PR #2/fix/schema-timestamp dependente do PR #1 aberto, sem merge/force-push. Reserva durável/reconciliação e validação n8n isolada continuam pendentes.

## QA-BIA-020 — Resposta incompatível é marcada como envio confirmado
Reprodução real local em ca4b038: null, objeto vazio e corpo com error/status 400 recebiam enviado=true quando o helper HTTP resolvia. Isso podia liberar o gate estrutural de persistência sem recibo identificável. Reproduzido no Code exportado com stub, não em serviço real.

Entregue: exigir objeto com key.id string não vazia e ausência de erro explícito. Resposta incompatível gera false/indeterminado, preservando erro/corpo recebido, origem/destinatário/texto. Caminho HTTP de exceção anterior e sucesso válido preservados; sem retry, alteração de grafo/SQL/schema/dados ou serviço novo. Não presume entrega/leitura nem falha definitiva em resultado incerto.

Critério baseado no código primário da Evolution 2.3.7/Baileys, versão definida no compose: textMessage → sendMessageWithTyping → prepareMessage preserva key e retorna messageRaw. Commit upstream cd800f2976e1e5b682fbf86a01ee4d85ae61f370, método prepareMessage em https://github.com/evolution-foundation/evolution-api/blob/cd800f2976e1e5b682fbf86a01ee4d85ae61f370/src/api/integrations/channel/whatsapp/whatsapp.baileys.service.ts#L4652 e estados em https://github.com/evolution-foundation/evolution-api/blob/cd800f2976e1e5b682fbf86a01ee4d85ae61f370/src/utils/renderStatus.ts. Exige somente recibo mínimo; outros canais/versões precisam de validação própria.

Aceitação: 14 formas incompatíveis não confirmam; cinco status identificados preservam corpo/status; uma única tentativa, erro e metadados conferidos. Dezenove casos novos, total 224 previsto, mantendo os 205 anteriores. Vetores locais aprovados; evidência real no Actions/PR #2. Gate true estrito e ramo false sem escritor continuam cobertos estruturalmente, sem executar n8n. Executar cd qa && mvn --batch-mode --no-transfer-progress test (Java 17/Node 22/Maven/Docker).

Limites/backlog: não é teste de Evolution/WhatsApp, entrega/leitura, autorização SQL ou runtime/item linking n8n; HTTP e autorização são simulados. Corpo incompatível pode acompanhar envio já ocorrido: resultado indeterminado exige reconciliação, sem retry automático. Reserva durável/reconciliação e validação n8n isolada continuam pendentes. Mesmo PR #2/fix/schema-timestamp dependente do PR #1 aberto; sem merge/force-push, dado/credencial real ou mensagem externa.

## QA-BIA-021 — Histórico descarta o ID disponível no recibo da resposta
Reconfirmado na consulta de 05e85e0: message_id era sempre NULL no INSERT assistant, mesmo quando o remetente já retornava response.key.id. Faltava essa identidade externa na persistência para rastrear a resposta.

Entregue: persistir string não vazia de response.key.id no campo existente, escapando apóstrofos sem mudar o valor. Ausente/incompatível/vazio mantém NULL para legado. Não altera origem interna, conteúdo, grafo, remetente, schema ou dados antigos. Unicidade existente preservada: colisão gera 23505 e rollback da instrução completa, sem sobrescrever/assumir registro de outra origem.

Aceitação/regressão: saída real do remetente com ID simples/apóstrofo chega à SQL real e mantém ID externo, origem interna e par de histórico. Colisões com user/assistant/outro telefone deixam snapshots de linhas intactos e nenhum histórico parcial; legado sem recibo mantém NULL. Seis novos casos Java/PostgreSQL, total 230 previsto, com os anteriores mantidos. Renderização local aprovada; evidência integral no Actions/PR #2. Executar cd qa && mvn --batch-mode --no-transfer-progress test (Java 17/Node 22/Maven/Docker).

Limites/backlog: IDs externos iguais são rejeitados, não tratados como sucesso idempotente. Isso não reserva tentativa nem impede envio concorrente ou repetido com outro ID; persistência que falha após envio exige reconciliação, sem retry automático. SQL/JDBC real em PostgreSQL descartável, HTTP/filtro fictícios; não executa runtime/nós/item linking n8n ou serviço real. Sem dependência/migração, dado/credencial real ou mensagem externa. Continua no PR #2/fix/schema-timestamp, dependente do PR #1 aberto, sem merge/force-push. Próximos passos: reserva durável/reconciliação e validação isolada n8n.


## QA-BIA-022 — Reapresentação sequencial da persistência confirmada

Antes, reapresentar ao escritor o mesmo recibo já gravado gerava SQLSTATE 23505. Agora, novas respostas com recibo também gravam atomicamente o vínculo explícito entre assistant e seu par de histórico entrada/saída em vinculos_historico_resposta. A consulta retorna a resposta existente com persistencia_reutilizada=true somente se recibo, telefone, nome, texto, origem user e os conteúdos/direções do par coincidirem. Uma gravação nova retorna false. Não chama o remetente novamente nem cria/atualiza linhas nessa reutilização.

Banco novo recebe a tabela no inicializador. Em banco existente, revisar/testar em cópia isolada a migração 003-vinculos-historico-resposta.sql após 002 e antes de importar o workflow. Não recriar volume. A migração é repetível no schema anterior conhecido e não associa registros legados por aproximação. Sem vínculo, com histórico incompleto ou payload divergente, a unicidade continua rejeitando a instrução com 23505. Excluir um registro associado remove apenas o vínculo via FK CASCADE, sem apagar os demais registros; o conjunto incompleto deixa de qualificar para reutilização. Nenhuma migração em produção.

Aceitação/regressão: dois recibos idênticos (incluindo apóstrofo) reutilizam a mesma linha e mantêm snapshot integral; seis divergências recusam sem alteração; histórico removido não é reparado por inferência; migração aplicada duas vezes preserva legado; rejeição do vínculo reverte toda a gravação. Onze casos novos, BiaHistoryTest passa a 30; total previsto 241 Java/JUnit, com 79 PostgreSQL 16/JDBC descartável. Asserções de colisão anteriores mantidas. Executar cd qa && mvn --batch-mode --no-transfer-progress test (Java 17, Node 22, Maven e Docker). Renderização local e diff conferidos; execução integral/evidência no Actions e PR #2.

Limites/backlog: reutilização sequencial do escritor, sem retry HTTP ou nova tentativa externa. Concorrência de INSERT pode continuar em 23505; não reserva envio nem garante exatamente uma vez. Resposta sem recibo/origem não ganha associação inferida. HTTP/filtro são simulados, SQL é real no banco descartável; não executa runtime/item linking/nós n8n, Evolution/WhatsApp ou IA reais. Reserva durável/reconciliação e validação n8n isolada seguem pendentes. Mesmo PR #2/fix/schema-timestamp dependente do PR #1 aberto, sem merge/force-push, nova dependência, dado/credencial real ou mensagem externa.


## QA-BIA-023 — Recibo de outra conversa era aceito como envio confirmado

Reconfirmado localmente: response.key.id com remoteJid de outro telefone ou fromMe=false retornava enviado=true. Corrigido no Code Enviar mensagem: metadados opcionais presentes precisam indicar fromMe booleano true e remoteJid exatamente igual ao JID canônico enviado. Ausência continua compatível com recibo mínimo; NULL/tipo incorreto, outro telefone, grupo ou LID não são inferidos/convertidos.

Aceitação: nove recibos incompatíveis geram false/indeterminado, preservando corpo para inspeção e identidade da entrada, sem nova tentativa; dois recibos parcialmente informados e coerentes continuam aceitos. Onze regressões Java novas; 252 casos previstos, com os 241 anteriores mantidos. Treze vetores locais passaram. Execução completa no Actions/PR #2; reprodução cd qa && mvn --batch-mode --no-transfer-progress test (Java 17, Node 22, Maven, Docker).

Limites: HTTP fictício, Code exportado via adaptador, sem runtime/item linking n8n ou serviço real. Não verifica entrega/leitura, não resolve LID nem garante ausência de envio em resultado contraditório. Reconciliar sem retry automático. Nenhuma migração, dependência ou dado/credencial real; mesmo PR #2/fix/schema-timestamp dependente do PR #1 aberto, sem merge/force-push. Próximas pendências: reserva durável/reconciliação e validação n8n isolada.


## QA-BIA-024 — Status opcional inválido era aceito como confirmação

Reconfirmado em `de4751f` com o Code real isolado: recibo com key.id válido e status null, false, -1, 1.5, objeto, texto desconhecido ou "400" gerava enviado=true. Um ID não torna um status incompatível uma confirmação válida.

Correção: quando status está presente, exige um dos nomes exatos PENDING/SERVER_ACK/DELIVERY_ACK/READ/PLAYED ou inteiro de 1 a 5. Campo ausente mantém recibo mínimo compatível. Valores nulos, booleanos, desconhecidos, fracionários, texto numérico ou nomes modificados ficam indeterminados, preservando corpo/identidade/texto e uma única tentativa, sem retry. Mantém rejeição de erro/ID/identidade anteriores. Somente Code Enviar mensagem mudou; grafo, outros nós, SQL/schema e dados não mudam.

Contrato consultado na versão fixada: https://github.com/evolution-foundation/evolution-api/blob/cd800f2976e1e5b682fbf86a01ee4d85ae61f370/src/utils/renderStatus.ts mapeia 0=ERROR e 1..5 aos cinco estados conhecidos. A validação local aceita somente os estados não erro; não infere sucesso a partir de status HTTP textual.

Aceitação: 14 casos incompatíveis geram enviado=false booleano/resultado indeterminado, mantêm erroBody e metadados, e não retornam recibo confirmado. Cinco estados numéricos válidos preservam o corpo sem afirmar entrega/leitura. Dezenove regressões Java novas, remetente passa a 60 casos e suíte a 271, mantendo os 252 anteriores (79 PostgreSQL). Vinte e seis vetores locais, sintaxe e diff aprovados; Maven/Docker indisponíveis localmente, evidência integral no Actions/PR #2.

Limites: HTTP fictício e Code exportado via adaptador; não executa runtime/item linking n8n, Evolution/WhatsApp/IA reais ou envio externo. Recibo incompatível pode acompanhar envio já ocorrido: reconciliar sem retry automático. Reserva durável/reconciliação e execução n8n isolada seguem pendentes. Mesmo PR #2/fix/schema-timestamp dependente do PR #1 aberto; sem merge/force-push, migração, serviço/dependência nova ou dado/credencial real. Executar cd qa && mvn --batch-mode --no-transfer-progress test (Java 17, Node 22, Maven, Docker).

## QA-BIA-025 — Tratamento de rejeição HTTP falha com null e perde diagnóstico vazio
Reconfirmado em 35c39d3 com o Code real isolado: throw null dentro do HTTP provoca Cannot read properties of null (reading message) no catch; response.body=false é trocado pelo objeto de erro devido ao uso de ||. Não é ocorrência comprovada em Evolution/n8n real.

Correção somente no catch de Enviar mensagem: acesso seguro a rejeição primitiva, mensagem textual válida ou fallback explícito, preservação por presença de response.body/error/cause (inclusive null/false/zero/string vazia), status existente e resultadoEnvio=indeterminado. Mantém enviado=false, origem/destinatário/texto/corpo enviado e uma tentativa, sem retry. Exceção após HTTP não prova que nada foi enviado; requer reconciliação. Grafo, demais nós, SQL/schema e dados intactos.

Aceitação: dez rejeições não padronizadas e quatro corpos falsy não lançam exceção adicional, não confirmam envio e preservam evidência/identidade. Quatorze regressões Java novas, remetente passa a 74 e suíte a 285, mantendo os 271 anteriores e os 79 PostgreSQL. Adaptador ganhou somente throwValue explícito para rejeitar com o valor JSON escolhido; caminhos anteriores de Error/resposta preservados. Dezessete vetores locais, sintaxe e igualdade dos demais nós aprovados; Maven/Docker indisponíveis localmente, resultado integral no Actions/PR #2.

Limites: Code exportado via adaptador com HTTP/autorização fictícios; não executa runtime/item linking n8n, Evolution/WhatsApp/IA ou envio externo. Não reserva tentativa, não garante exatamente uma vez nem implementa reconciliação/retry. PostgreSQL segue descartável na suíte. Sem migração, dependência/serviço novo, dado/credencial real; mesma branch fix/schema-timestamp dependente do PR #1 aberto, sem merge/force-push. Executar cd qa && mvn --batch-mode --no-transfer-progress test (Java 17, Node 22, Maven, Docker).

## QA-BIA-026 — NUL aceito no filtro bloqueia persistência textual
Reconfirmado em e47bc3b: sete entradas com NUL em conversation/text/caption, pushName, messageId ou messageType eram emitidas para os próximos nós. PostgreSQL 16 não armazena caractere de código zero em text/varchar: https://www.postgresql.org/docs/16/datatype-character.html. O filtro agora recusa o evento inteiro nesses campos antes da persistência, sem remover caracteres ou modificar IDs para fazê-los caber no banco. Não amplia o descarte para quebras de linha/tabulação/Unicode válidos.

Aceitação: sete variantes NUL geram zero itens tanto em evento direto quanto em body, sem mutação do payload. Os quatro canais válidos mantêm acentos, apóstrofos, quebras, tabulação, emoji, nome, ID, tipo e timestamp. Novo teste JDBC com schema real confirma SQLSTATE 22021 para parâmetro contendo NUL e preservação da mensagem válida, sem linha parcial; isso não executa o runtime n8n.

Oito casos novos do filtro (sete parametrizados e um positivo com quatro canais) e um PostgreSQL: 294 Java/JUnit previstos, com 46 de filtro e 80 PostgreSQL. Os 285 anteriores e suas asserções permanecem intactos. Só o Code do filtro mudou no workflow; demais nós/grafo, SQL, schema, migrações, adaptadores e dependências preservados. Vetores locais e sintaxe do Code aprovados; Java/Maven/Docker indisponíveis localmente. Resultado integral/logs no Actions/PR #2.

Limites: recusa conservadora de eventos textuais incompatíveis, sem reparo/quarentena/reprocessamento automático ou diagnóstico externo. Não é execução n8n, Evolution/WhatsApp/IA real ou envio externo. PostgreSQL usa container descartável, sem .env/banco/dado/credencial reais. Reserva durável/reconciliação e n8n isolado continuam pendentes; nenhum retry ou garantia de exatamente uma vez. Mesma branch fix/schema-timestamp/PR #2 dependente do PR #1 aberto, sem merge/force-push. Reproduzir: cd qa && mvn --batch-mode --no-transfer-progress test (Java 17/Node 22/Maven/Docker).

## QA-BIA-027 — Telefone maior que a coluna do histórico passa pelo filtro
Reconfirmado em 8963053 com o Code exportado: JIDs de 21 e 40 dígitos geram itens. O schema atual define mensagens.telefone e leads.telefone como varchar(20), enquanto as tabelas whatsapp aceitam text; assim uma entrada incompatível podia avançar e falhar na persistência posterior. A recusa agora ocorre no filtro para parte numérica acima de 20, sem truncar ou converter identidade. Não impõe novas regras para números de 1 a 20 já aceitos e não verifica existência de número WhatsApp.

Aceitação: 21/40 dígitos geram zero itens em evento direto/body, com payload intacto. Limites de 1/20 preservam identidade, quatro canais de texto e metadados em ambos os envelopes. Novo JDBC no schema real confirma 20 preservado e 21 recusado com SQLSTATE 22001 em leads/mensagens, sem linha parcial nem truncamento do registro anterior. Quatro casos parametrizados do filtro e um PostgreSQL novos: total 299 Java/JUnit previsto, com 50 filtro e 81 PostgreSQL. Os 294 anteriores, grafo, demais nós, SQL/schema/migrações, adaptadores e dependências intactos.

Validação local do Code e sintaxe/diff; conferir execução integral/logs no Actions/PR #2 antes de declarar aprovado. Filtro via adaptador não executa runtime/nós/item linking n8n, Evolution/WhatsApp/IA ou envio externo; SQL/JDBC é real em PostgreSQL 16 descartável. Não migra dados anteriores nem reserva envio/reconcilia tentativas; esses itens e n8n isolado seguem pendentes. Mesma branch fix/schema-timestamp dependente do PR #1 aberto, sem merge/force-push, serviço/dependência nova ou dado/credencial real. Reproduzir: cd qa && mvn --batch-mode --no-transfer-progress test (Java 17/Node 22/Maven/Docker).

## QA-BIA-028 — Recibo com NUL no ID era confirmado antes de falhar no histórico
Reconfirmado em 0153577 pelo Code real isolado: key.id contendo NUL retorna enviado=true e entra no campo response. O escritor usa esse ID textual no histórico; NUL já é incompatível com PostgreSQL conforme a evidência real de QA-BIA-026. Não é uma falha observada em Evolution/n8n real.

Correção: recibo com NUL em qualquer posição do key.id passa ao resultado indeterminado existente: enviado=false booleano, erroBody original preservado e sem response confirmado. Não remove NUL nem inventa outro ID. O HTTP já foi tentado uma vez; não prova ausência de envio, não repete automaticamente e exige reconciliação. IDs sem NUL preservam a compatibilidade anterior, inclusive Unicode/apóstrofo/quebras/tabulação/espaços literais.

Aceitação: três casos parametrizados Java recusam NUL inicial/intermediário/final, mantendo identidade/origem/texto, corpo da tentativa, recibo bruto e uma única chamada HTTP fictícia. Um positivo verifica três IDs sem NUL sem normalização. Quatro casos novos: total previsto 303 Java/JUnit, com 78 do remetente e os 81 PostgreSQL anteriores. Os 299 anteriores, suas asserções, adaptadores, demais nós, grafo, SQL/schema/migrações/dependências permanecem intactos. Seis vetores do Code real isolado aprovados; resultado integral/logs devem ser conferidos no Actions/PR #2.

Limites: executa Code exportado via adaptador com HTTP/autorização fictícios, sem runtime/nós/item linking n8n, Evolution/WhatsApp/IA ou envio externo. A suíte PostgreSQL usa containers descartáveis; esta etapa não afirma persistência de recibo recusado nem adiciona integração real. Reserva durável/reconciliação e n8n isolado continuam pendentes. Sem dado/credencial real, serviço/dependência nova, migração, merge ou force-push. Mesma branch fix/schema-timestamp, PR #2 dependente do PR #1 aberto e fora da main. Executar cd qa && mvn --batch-mode --no-transfer-progress test (Java 17/Node 22/Maven/Docker).

## QA-BIA-029 — Unicode incompleto aceito antes da autorização jsonb
Reconfirmado em 574b7a2 com o filtro real isolado: surrogates UTF-16 altos/baixos sem par em texto, pushName, messageId e tipo geram itens. JSON.stringify conserva esses valores como escapes, mas a autorização usa ::jsonb, que exige pares válidos (https://www.postgresql.org/docs/16/datatype-json.html). Não é ocorrência observada em Evolution/n8n real.

Correção: o filtro exige pares UTF-16 completos nos mesmos campos textuais já validados, além de recusar NUL. Descarta o evento inteiro antes dos próximos nós, sem remover/substituir caracteres nem transformar identidade. Emojis e demais pares válidos, inclusive limites do plano suplementar, permanecem literais. Sem dependência de API nova de String.

Aceitação: dois casos parametrizados cobrem surrogate alto/baixo inicial/intermediário/final nos quatro canais e três metadados, em evento direto/body, sem mutação. Um positivo preserva pares válidos, Unicode, quebras/tabulação e metadados. Um teste JDBC usa o schema real: ::jsonb recusa quatro sequências inválidas com 22P02 sem linha parcial e preserva texto válido. Quatro casos novos: 307 Java/JUnit previstos, com 53 do filtro e 82 PostgreSQL; os 303 anteriores e suas asserções intactos. 110 vetores isolados e sintaxe do Code aprovados. Java/Maven/Docker não executados localmente; conferir execução integral/logs no Actions/PR #2 antes de declarar aprovado.

Limites: execução do Code via adaptador, não runtime/nós/item linking n8n, webhook, Evolution/WhatsApp/IA ou envio externo. JDBC é PostgreSQL 16 real descartável, sem banco/credencial de produção. Não implementa reparo/quarentena, reserva durável/reconciliação ou retry; essas pendências e validação n8n isolada permanecem. Somente o filtro mudou no workflow; grafo/demais nós/SQL/schema/migrações/adaptadores/dependências preservados. Mesma branch fix/schema-timestamp/PR #2 dependente do PR #1 aberto, fora da main e sem merge/force-push. Executar cd qa && mvn --batch-mode --no-transfer-progress test (Java 17/Node 22/Maven/Docker).

## QA-BIA-030 — Recibo com UTF-16 incompleto confirmava identidade incompatível
Reconfirmado em 5f55993 com o Code exportado isolado: IDs com unidades D800/DBFF/DC00/DFFF sem par retornavam enviado=true. A entrada já exige Unicode completo (QA-BIA-029), mas o recibo validava somente NUL. Uma identidade textual incompleta não deve ser reparada para seguir ao histórico.

Correção somente em Enviar mensagem: ID exige pares UTF-16 completos, mantendo a recusa de NUL/tipo/vazio e as verificações anteriores de status/identidade. Valor incompatível retorna enviado=false/resultadoEnvio=indeterminado, com recibo bruto em erroBody e sem response confirmado. A requisição já ocorreu: não afirma ausência de envio e não repete HTTP. IDs válidos preservam apóstrofo, acentos, espaços, quebras/tabulação e pares suplementares literalmente.

Aceitação: quatro casos Java parametrizados cobrem os limites de surrogate alto/baixo no início/meio/fim; um positivo cobre pares válidos nos limites do plano suplementar e emoji repetido. Cinco casos novos, 312 previstos: 83 remetente e os 82 PostgreSQL anteriores. Os 307 anteriores, asserções, adaptadores, grafo/demais nós, SQL/schema/migrações e dependências permanecem intactos. 21 vetores isolados do Code e sintaxe aprovados; resultado/logs integrais no Actions/PR #2 antes de declarar aprovado.

Limites: HTTP/autorização fictícios e Code exportado, sem runtime/nós/item linking n8n, Evolution/WhatsApp/IA ou envio externo. Diagnóstico preservado na saída não é armazenamento durável. PostgreSQL real da suíte é descartável; esta etapa não adiciona migração ou teste de persistência de recibo recusado. Reserva durável/reconciliação e validação n8n isolada seguem pendentes. Mesma branch fix/schema-timestamp dependente do PR #1 aberto, fora da main, sem merge/force-push, dado/credencial real ou serviço/dependência nova. Reproduzir: cd qa && mvn --batch-mode --no-transfer-progress test (Java 17, Node 22, Maven e Docker).

## QA-BIA-031 — Resposta da IA com Unicode incompleto seguia à validação
Reconfirmado em 6ec6825 com o Code exportado: Chamar IA aceitava unidades UTF-16 isoladas e limpeza/validador mantinham esse texto. A autorização seguinte converte JSON.stringify($json) para jsonb, que não aceita esses escapes, conforme a regressão PostgreSQL já existente. Não se afirma que o fluxo completo enviava esse conteúdo: a consulta de autorização pode recusá-lo antes do HTTP.

Chamar IA agora verifica pares UTF-16 completos em response.content[0].text antes de limpar ou cortar. Unidade isolada gera Resposta da IA com Unicode incompleto e nenhum item de saída. Não troca caracteres, não fabrica fallback nem repete a chamada IA. Texto Unicode válido continua literal; tipo não textual mantém seu erro anterior. Somente esse Code muda, sem alterar prompts/modelo/limites, demais nós, SQL/grafo, adaptadores ou dependências.

Aceitação: quatro casos Java parametrizados (D800/DBFF/DC00/DFFF), cada um no início/meio/fim e após o limite de corte, com e sem histórico; um positivo percorre IA/limpeza/validador/remetente com pares nos limites suplementares e emoji. São cinco casos novos, 317 previstos (25 tipos e os 82 PostgreSQL anteriores), preservando os 312 casos/asserções anteriores. Reprodução isolada: 32/32 aceitos antes e recusados depois; seis sequências válidas aprovadas, sem mutação da entrada. Sintaxe do Code aprovada. Resultado integral/logs no Actions/PR #2 antes de declarar aprovado.

Limites: IA, HTTP e autorização da sequência são fixtures; executar os Code não executa runtime/nós/item linking n8n ou integração Anthropic/Evolution/WhatsApp. JDBC da suíte usa PostgreSQL 16 descartável. A regra verifica apenas o texto retornado pela IA, não todos os metadados ou respostas prontas. Sem serviço/credencial/dado real, envio externo ou migração. Reserva durável/reconciliação e validação n8n isolada permanecem pendentes. Mesma branch fix/schema-timestamp/PR #2 dependente do PR #1 aberto, fora da main e sem merge/force-push. Reproduzir: cd qa && mvn --batch-mode --no-transfer-progress test.

## QA-BIA-032 — Resposta da IA perdia blocos textuais posteriores
Reconfirmado em 3b144b9 pelo Code exportado: uma resposta com dois blocos textuais retorna somente o primeiro, pois Chamar IA lê content[0].text. O contrato documenta content como lista de blocos (https://platform.claude.com/docs/en/api/messages/create). A reprodução foi isolada, não uma chamada Anthropic ou execução n8n.

Correção: Chamar IA exige array não vazio, reúne todos os blocos textuais na ordem com uma linha vazia entre eles e aplica as validações/limpeza/limite de 650 já existentes ao texto combinado. Bloco deve ser objeto com text string; type, quando presente, precisa ser text. Ausência de type preserva o formato textual antes aceito. Bloco incompatível em qualquer posição recusa toda a resposta com o erro anterior, sem saída parcial, fallback ou retry. Conteúdo só de espaços mantém erro de resposta vazia; Unicode incompleto em bloco posterior é recusado antes do corte. Não habilita thinking/tools nem muda modelo, prompt, orçamento ou regras de saída.

Aceitação: dez casos Java novos (327 previstos, 35 na classe de tipos) cobrem dois/três blocos com/sem histórico até o remetente fictício, ordem/parágrafos/metadados; bloco inválido no início/meio/fim; content vazio/objeto indexado/tipo incorreto; texto vazio; Unicode incompleto depois do orçamento; limite global de 650. Os 317 anteriores e asserções, adaptadores, grafo, demais nós, SQL/schema/migrações e dependências permanecem intactos. 27 vetores do Code real isolado e sintaxe aprovados, sem mutação da entrada. Java/Maven/PostgreSQL integrais e logs devem ser conferidos no Actions/PR #2 antes de declarar aprovação.

Limites: IA, autorização e HTTP são fixtures; não executa runtime/nós/item linking n8n nem Anthropic/Evolution/WhatsApp reais. PostgreSQL/JDBC da suíte é real em containers descartáveis. Não garante que respostas acima do limite serão enviadas integralmente: preserva o corte anterior sobre o conjunto. Reserva durável/reconciliação e validação n8n isolada continuam pendentes. Sem dado/credencial real, envio externo, dependência/serviço novo, migração, merge ou force-push. Mesma branch fix/schema-timestamp/PR #2 dependente do PR #1 aberto e fora da main. Reproduzir: cd qa && mvn --batch-mode --no-transfer-progress test.

## QA-BIA-033 — Resposta interrompida pelo orçamento era tratada como concluída
Reconfirmado em 79628f7 pelo Code exportado: content textual com stop_reason=max_tokens produz item de resposta, mesmo terminando em "você deve". Chamar IA não consultava o motivo de parada. O contrato oficial descreve max_tokens e model_context_window_exceeded como interrupção por limite: https://platform.claude.com/docs/en/build-with-claude/handling-stop-reasons . Reprodução isolada com HTTP fictício, sem chamada Anthropic/n8n.

Correção: esses dois motivos explícitos geram Resposta da IA interrompida pelo limite de geração antes de reunir/limpar/cortar o texto, sem item de saída, fallback, retry ou aumento de orçamento. end_turn e formato anterior sem stop_reason mantêm as regras de blocos/texto/metadados existentes; esta entrega não valida todos os motivos ou exige o campo ausente em formatos legados. Saudações prontas continuam sem HTTP. Modelo, prompts, max_tokens=350, temperatura, demais nós/grafo, SQL, adaptadores e dependências intactos.

Aceitação: quatro casos Java novos, 331 previstos (39 tipos e os 82 PostgreSQL anteriores), mantêm os 327 anteriores. Dois parametrizados cobrem os motivos em um/dois blocos e texto acima do corte, com/sem histórico, sem item, retry ou mutação, com orçamento preservado. Um positivo verifica end_turn e ausência do campo até remetente fictício; outro preserva duas saudações sem HTTP. Conferir resultado/logs integrais no Actions/PR #2.

Limites: Code exportado com IA/HTTP/autorização fictícios, sem runtime/nós/item linking n8n ou Anthropic/Evolution/WhatsApp reais. PostgreSQL/JDBC da suíte é real e descartável. Não oferece recuperação automática do texto truncado, reserva durável/reconciliação ou garantia de execução operacional; validação n8n isolada continua pendente. Sem dados/credenciais reais, envios externos, dependência/serviço novo, migração, merge ou force-push. Branch fix/schema-timestamp, PR #2 dependente do PR #1 aberto, fora da main. Reproduzir: cd qa && mvn --batch-mode --no-transfer-progress test.

## QA-BIA-034 — Motivo de parada sem conclusão natural seguia como orientação final
Reconfirmado em af2470f pelo Code exportado: stop_reason=pause_turn (também tool_use, refusal, stop_sequence, valor desconhecido ou tipo inválido) com content textual ainda gera item de resposta. O nó não configura ferramentas ou stop_sequences, nem continua turnos pausados. O contrato oficial diferencia conclusão natural dos demais motivos: https://platform.claude.com/docs/en/build-with-claude/handling-stop-reasons . Reprodução com HTTP fictício, sem Anthropic/n8n reais.

Correção: após manter os dois erros específicos de limite de QA-BIA-033, Chamar IA só aceita stop_reason explícito igual a end_turn. Qualquer outro valor presente, inclusive null, vazio ou tipo incompatível, gera Resposta da IA sem conclusão natural antes de reunir/limpar/cortar o texto. A ausência do campo mantém compatibilidade legada; os positivos de end_turn e ausência até remetente fictício, limites e saudações continuam nos testes anteriores. Sem fallback, ferramentas, continuação automática, retry, aumento de orçamento ou mensagem externa. Modelo, prompts, temperatura, demais nós/grafo, SQL, adaptadores e dependências intactos.

Aceitação: doze casos parametrizados Java novos, 343 previstos (51 na classe de tipos e 82 PostgreSQL), mantêm os 331 anteriores e suas asserções. Cobrem quatro motivos conhecidos não aceitos, desconhecido, vazio/caixa incorreta e cinco tipos inválidos, com/sem histórico em um/dois blocos ou texto acima do corte. Conferem erro/ausência de item, uma única chamada IA fictícia, orçamento/modelo/configuração e entrada intactos. Sondagem local: 72 retornos aceitos antes, todos recusados depois; quatro positivos preservam end_turn, ausência e erros específicos de limite. Sintaxe e comparação do workflow confirmam alteração somente no Code de Chamar IA. Conferir Java/JUnit/PostgreSQL integrais e logs no Actions/PR #2 antes de declarar aprovado.

Limites: Code exportado com IA/HTTP/autorização fictícios não executa runtime/nós/item linking n8n nem integra Anthropic/Evolution/WhatsApp. PostgreSQL/JDBC da suíte é real em containers descartáveis. Ausência legada do motivo não comprova conclusão pela API real; não há recuperação operacional, reserva durável/reconciliação ou garantia exatamente uma vez. Validação n8n isolada continua pendente. Sem dados/credenciais reais, envio externo, serviço/dependência nova, migração, merge ou force-push. Branch fix/schema-timestamp, PR #2 dependente do PR #1 aberto, fora da main. Reproduzir: cd qa && mvn --batch-mode --no-transfer-progress test.

## QA-BIA-035 — Saída só de formatação podia seguir como mensagem aparentemente vazia
Reconfirmado em 7ad1429 com Code real e HTTP fictício: content textual apenas U+200B (também joiners, marcas direcionais e outros Cf) produz item consultivo mesmo sem texto exibível. Um prefixo de 700 U+200B seguido de texto visível também termina somente em formatação após o corte de 650. Não houve chamada Anthropic/Evolution/n8n real. Referência de categorias Unicode: https://www.unicode.org/reports/tr44/#General_Category_Values .

Correção: depois da limpeza/corte, Chamar IA recusa a saída que contém Cf e fica vazia ao desconsiderar somente espaços, Cf e Cc, com Resposta da IA sem conteúdo visível. Não remove formatação de textos válidos, muda o limite, fabrica fallback ou repete HTTP. Emojis com ZWJ, ZWNJ em palavras e formatação direcional com texto continuam literais. Casos antigos sem Cf mantêm suas regras/erros/fallback; saudações prontas continuam sem IA.

Aceitação: onze Java/JUnit novos, 354 previstos (62 tipos e 82 PostgreSQL), mantendo os 343 anteriores intactos. Nove parametrizados cobrem Cf isolado/com espaços/controles/múltiplos blocos/texto longo, com/sem histórico; um recusa prefixo apenas de formatação após corte; um positivo percorre IA/limpeza/validador/remetente fictício preservando texto/emoji/metadados. Exigem ausência de item/fallback/retry, uma chamada IA fictícia e configuração/entrada preservadas. Sondagem local: 56 retornos aceitos antes e recusados depois; duas sequências positivas aprovadas. Sintaxe de todos os Code e comparação do workflow confirmam mudança só em Chamar IA. Conferir Java/PostgreSQL integrais e logs no Actions/PR #2.

Limites: recusa específica de saída só de espaços/Cf/Cc contendo Cf; não é avaliação visual de qualquer caractere/marca isolada ou qualidade da orientação. IA/HTTP/autorização fictícios, sem runtime/nós/item linking n8n ou Anthropic/Evolution/WhatsApp reais. PostgreSQL/JDBC da suíte é real em containers descartáveis. Reserva durável/reconciliação, recuperação operacional e validação n8n isolada continuam pendentes. Sem credenciais/dados reais, envio externo, migração, serviço/dependência nova, merge ou force-push. Branch fix/schema-timestamp, PR #2 dependente do PR #1 aberto, fora da main. Reproduzir: cd qa && mvn --batch-mode --no-transfer-progress test.

## QA-BIA-036 — Entrada só de formatação/controles seguia ao atendimento
Reconfirmado em 75b3037 pelo Code real Filtrar e Extrair Dados: conversation contendo U+200B, joiners isolados, marcas direcionais, soft hyphen ou controles sem texto retorna um item, pois trim não os elimina. Os quatro canais suportados e eventos diretos/body reproduzem 72 entradas aparentemente vazias aceitas. O grafo encaminha itens do filtro aos escritores; a reprodução foi da unidade exportada, sem persistência ou serviço externo.

Correção: o teste de vazio do filtro desconsidera espaços, categorias Unicode Cf e Cc somente para decidir se existe conteúdo. Quando não resta nada, retorna zero itens antes dos nós de lead/mensagem/contexto/IA. Não remove caracteres de uma mensagem aceita, não repara identidades e não fabrica resposta/fallback. Emoji com ZWJ, ZWNJ entre letras e texto com marcas direcionais continuam literais; nome/ID/tipo não ganham essa restrição. Sem nova política para marcas combinantes ou avaliação visual universal.

Aceitação: cinco Java/JUnit novos (quatro canais parametrizados negativos e um positivo), 359 previstos, sendo 58 de filtro e os 82 PostgreSQL anteriores. Negativos cobrem nove sequências, evento direto/body e entrada intacta; positivos conferem o JSON completo nos quatro canais e ambos envelopes, incluindo texto, emoji, apóstrofo, quebras/tabulação, identidade, nome/tipo com Cf e timestamp preservados. Mantêm os 354 casos e asserções anteriores, adaptadores, grafo/demais nós, SQL/schema/migrações, modelo/prompts e dependências. Sondagem local: 72 casos aceitos antes e descartados depois; 32 positivos idênticos antes/depois; sintaxe aprovada. Conferir regressão integral/logs no Actions e PR #2 antes de declarar aprovada.

Limites: Java chama Node com adaptador mínimo sem HTTP/banco; não executa runtime/nós/item linking n8n, webhook ou Evolution/WhatsApp/Anthropic reais. Os testes JDBC da suíte executam PostgreSQL 16 descartável. O descarte se aplica ao filtro atualizado, sem limpar histórico existente. Reserva durável/reconciliação, recuperação operacional e validação n8n isolada continuam pendentes. Nenhum dado/credencial real, envio externo, dependência/serviço novo ou migração. Branch fix/schema-timestamp, PR #2 dependente do PR #1 aberto, fora da main, sem merge/force-push. Reproduzir: cd qa && mvn --batch-mode --no-transfer-progress test.


## QA-BIA-037 — Remetente aceitava saída final só de formatação
Reconfirmado em 9a1ef4f com o Code Enviar mensagem e HTTP fictício: texto autorizado com U+200B, joiners isolados, marcas direcionais ou soft hyphen ainda tenta envio e pode marcar enviado=true se o stub devolver recibo. A guarda anterior só conferia string vazia. Proteções do filtro de entrada e de Chamar IA não substituem a validação final do remetente; esta reprodução é da unidade exportada, sem afirmar passagem por todo o grafo/n8n.

Correção: depois da limpeza e restauração de URLs, a guarda final considera vazio o texto formado somente por espaços/Cf/Cc e lança o erro já existente Texto da resposta vazio antes do HTTP. Sem chamada, recibo, item indeterminado, fallback ou retry. Não remove formatação de conteúdo válido nem muda metadados, autorização, normalização de destinatário ou política de recibos. Pontuação literal continua conteúdo; não é avaliação visual universal.

Aceitação: seis casos JUnit novos, 365 previstos (89 remetente e 82 PostgreSQL), preservam os 359 anteriores e asserções. Quatro parametrizados verificam nove sequências literais, com asteriscos, itálico de uma linha e controles; erro sem calls/result. Um positivo compara saída completa/recibo/metadados em dez textos com emoji/ZWJ/ZWNJ/direção/URL, outro conserva underscores literais entre linhas. Sondagem local: 36 casos antes enviados ao stub e depois recusados; dez positivos idênticos, entrada intacta e sintaxe de todos os Code aprovada. Uma hipótese negativa de itálico atravessando linhas foi corrigida no probe: os underscores permanecem visíveis na limpeza existente, por isso são caso positivo; a aplicação não foi alterada para removê-los. Só o Code do remetente muda; grafo/demais nós, SQL/migrações, adaptadores e dependências intactos. Conferir Java/JUnit/PostgreSQL e logs no Actions/PR #2 antes de declarar aprovado.

Limites: Java/Node com HTTP/autorização fictícios, sem runtime/nós/item linking n8n, webhook ou Evolution/WhatsApp/IA reais. PostgreSQL/JDBC da suíte é real descartável. A recusa só vale quando o texto final não contém nada fora de espaços/Cf/Cc; não limpa histórico nem garante exatamente uma vez. Reserva durável/reconciliação, recuperação operacional e n8n isolado continuam pendentes. Sem dado/credencial real, envio externo, migração, serviço/dependência nova, merge ou force-push. Branch fix/schema-timestamp, PR #2 dependente do PR #1 aberto, fora da main. Reproduzir: cd qa && mvn --batch-mode --no-transfer-progress test.


## QA-BIA-038 — Texto final com UTF-16 incompleto podia tentar envio
Reconfirmado em 93a92cc com o Code Enviar mensagem e HTTP fictício: unidades substitutas isoladas U+D800/U+DBFF/U+DC00/U+DFFF, em início/meio/fim, texto literal/Markdown/link/misturado com emoji completo tentam envio e podem receber enviado=true do stub. Guardas anteriores da entrada/IA não validam o texto final desta unidade; não se afirma passagem desse defeito por todo o grafo/n8n.

Correção: após limpeza/restauração de URLs, o remetente confere pares UTF-16 completos e lança Texto da resposta contém UTF-16 incompleto antes do HTTP. Não troca caracteres por U+FFFD, corta, fabrica fallback/recibo ou repete envio. Mensagem válida com emoji/ZWJ, extremos Unicode, acentos, quebras/tabulação e U+FFFD literal mantém conteúdo/metadados. Demais guardas e comportamento de erro/recibo permanecem.

Aceitação: cinco JUnit novos, 370 previstos (94 remetente e 82 PostgreSQL), preservam os 365 anteriores e asserções. Quatro parametrizados cobrem 48 negativos e exigem zero chamadas e ausência de item; um positivo compara saída completa/recibo/metadados em oito mensagens. Sondagem local com Code real reproduziu 48 tentativas antes e 48 recusas depois; oito positivos idênticos antes/depois, entrada intacta, sintaxe de todos os Code aprovada. Somente Code Enviar mensagem muda; grafo/demais nós, SQL/schema/migrações, suporte/adaptadores, modelo/prompts e dependências intactos. Conferir regressão integral Java/PostgreSQL e logs no Actions/PR #2 antes de declarar aprovado.

Limites: Java/Node com HTTP/autorização fictícios não executa runtime/nós/item linking n8n, webhook ou Evolution/WhatsApp/Anthropic reais. PostgreSQL/JDBC da suíte é real descartável. Recusa da unidade final não limpa histórico nem prova ocorrência pelo grafo completo, entrega externa ou exatamente uma vez. Reserva durável/reconciliação, recuperação operacional e n8n isolado continuam pendentes. Sem dado/credencial real, envio externo, migração, serviço/dependência nova, merge ou force-push. Branch fix/schema-timestamp, PR #2 base qa/test-automation dependente do PR #1 aberto; fora da main. Reproduzir: cd qa && mvn --batch-mode --no-transfer-progress test.


## QA-BIA-039 — Resultado atual herdava diagnóstico ou recibo anterior (14/12/2026)
Reconfirmado no head 8677ee1 com o Code real Enviar mensagem e HTTP fictício: entrada com campos de tentativa anterior produz sucesso ainda marcado como resultadoEnvio=indeterminado/erro antigo; recibo atual incompatível ou rejeição conserva response.key.id antigo. Isso mistura evidências no item, sem afirmar ocorrência através do grafo completo/n8n ou envio real.

Correção: os sete campos pertencentes ao remetente (enviado, resultadoEnvio, response, bodyEnviado, erroMensagem, erroStatus, erroBody) são retirados de uma cópia usada só na composição dos resultados. Cada saída recebe apenas o resultado/corpo/diagnóstico da tentativa atual. Mantém entrada usada para validação, texto/destinatário, correlação e demais metadados, inclusive campos de mesmo nome dentro de metadados aninhados. Sucesso não carrega erro/indeterminação antiga; resultado indeterminado não carrega recibo ou status antigo. Não cria retry, reautoriza ou deduplica tentativas.

Aceitação: nove casos JUnit novos (três parametrizados em três formatos herdados), 379 previstos, sendo 103 de remetente e os 82 PostgreSQL anteriores. Comparam item JSON completo, correlação/metadados, corpo atual e exatamente uma chamada fictícia. Todos os 370 casos/asserções anteriores preservados. Sonda local com Code real reproduziu três misturas antes e verificou sua ausência depois, sem rede; JSON e sintaxe de todos os Code aprovados. Só o Code do remetente muda; grafo/demais nós, SQL/schema/migrações, suporte/adaptadores e dependências intactos. Conferir regressão integral/logs no Actions/PR #2.

Limites: saída calculada por esta unidade com autorização/HTTP fictícios não prova execução de nós/item linking n8n, webhook, Evolution/WhatsApp/Anthropic reais, entrega externa ou exatamente uma vez. JDBC/PostgreSQL da suíte usa banco real descartável. Não migra histórico, não reconcilia tentativas passadas e não impede que uma tentativa já autorizada seja iniciada novamente. Reserva durável/reconciliação, recuperação operacional e n8n isolado permanecem pendentes. Sem dados/credenciais reais, envio externo, dependência/serviço novo, merge ou force-push. Branch fix/schema-timestamp, PR #2 base qa/test-automation dependente do PR #1 aberto, fora da main. Reproduzir: cd qa && mvn --batch-mode --no-transfer-progress test.


## QA-BIA-040 — Destinatário inválido era reinterpretado como telefone (15/12/2026)
Reconfirmado no Code real Enviar mensagem com HTTP fictício: LID/grupo, prefixo alfabético, notação científica, array/número JSON ou mais de 20 dígitos podiam virar sequência numérica e tentar envio. É reprodução da unidade exportada; não afirma passagem desses casos pela autorização/grafo completo ou envio real. O filtro de entrada já recusa LID e grupos, mas não substitui a validação final.

Correção: valida o destinatário escolhido antes da limpeza do texto/HTTP. Aceita string com telefone formatado (dígitos, espaços, + inicial, parênteses, pontos e hífens) ou JID canônico numérico @s.whatsapp.net, com 1 a 20 dígitos após normalização. Rejeita outros domínios/LID/grupos, tipos não textuais, caracteres fora do formato e excesso de dígitos com Destinatário inválido para envio, sem fallback alternativo, truncamento, item, recibo ou retry. Ausência de destinatário conserva o erro anterior. Não valida DDI/DDD ou existência física do número; limite segue o histórico existente.

Aceitação: seis JUnit novos, 385 previstos (109 remetente e 82 PostgreSQL), mantendo os 379 casos/asserções anteriores. Cinco parametrizados cobrem 16 negativos em cada alias, incluindo recusa de primário inválido com fallback válido; um positivo cobre 30 combinações dos cinco aliases, formatação/JID e limites 1/20 com requisição e saída JSON completas, correlação e metadados preservados. Sonda local reconfirmou sete tentativas antigas e sete recusas após a correção; quatro positivos idênticos. Sintaxe de todos os Code aprovada e comparação do workflow confirma mudança apenas no Code do remetente. Resultado Java/JUnit/PostgreSQL integral e logs no Actions/PR #2.

Limites: autorização/HTTP fictícios e Java chamando Code via Node não executam runtime/nós/item linking n8n, webhook ou Evolution/WhatsApp/Anthropic reais. PostgreSQL/JDBC da suíte é real descartável. Não comprova entrega, existência do telefone ou exatamente uma vez; reserva durável/reconciliação e validação n8n isolada permanecem pendentes. Sem dados/credenciais reais, envio externo, migração, dependência/serviço novo, merge ou force-push. Branch fix/schema-timestamp → qa/test-automation, dependente do PR #1 aberto, fora da main.


## QA-BIA-041 — Timestamp textual em outra base (16/12/2026)

O filtro convertia textos como `0x6553f100` em segundos e aceitava a mensagem. Agora o timestamp textual precisa usar sintaxe decimal antes da conversão. Números, texto decimal com espaços externos, frações, expoentes decimais e o tratamento de timestamp ausente conservam o fluxo anterior.

Aceitação — seis formatos não decimais produzem zero itens em evento direto e no envelope body. Timestamps decimais equivalentes mantêm o item completo e os milissegundos da data ISO. JUnit executa o Code exportado via adaptador Node. O PostgreSQL da suíte roda em container descartável.


## QA-BIA-042 — ID de entrada invisível (17/12/2026)

Um identificador não vazio formado só por espaços, formatação ou controles era encaminhado como chave de deduplicação. Como o SQL converte somente a string vazia em NULL, eventos com o mesmo identificador invisível podiam ser tratados como repetição ou colisão.

O filtro descarta esse tipo de evento antes de gravar. ID ausente ou vazio segue pelo caminho legado, e valores com conteúdo são mantidos literalmente. A regressão JUnit cobre os dois envelopes de entrada, sem runtime n8n ou chamadas externas.


## QA-BIA-043 — Campo sem conteúdo ocultava texto ou legenda (18/12/2026)

O filtro busca o primeiro conteúdo nos formatos já suportados, na ordem original. Campos ausentes, vazios ou compostos apenas de espaços, controles ou formatação não ocultam o texto ou a legenda seguinte. Um campo malformado antes do primeiro conteúdo continua fazendo o filtro recusar todo o evento.

A regressão JUnit cobre texto estendido e legendas de imagem ou vídeo nos dois envelopes. Também verifica a prioridade de texto quando ambos os campos têm conteúdo e a rejeição de tipo numérico ou NUL antes de uma legenda.


## QA-BIA-044 — Caracteres Unicode ignoráveis isolados (19/12/2026)

Alguns caracteres Unicode ignoráveis, como seletores de variação, passavam sozinhos pelo filtro. A verificação de conteúdo agora cobre essa propriedade Unicode. A decisão vale para texto e ID, sem remover caracteres de mensagens, legendas ou IDs aceitos.


## QA-BIA-045 — Nome padrão sobrescrevia nome conhecido (23/12/2026)

O filtro retorna nome=Cliente e pushName vazio quando o evento não informa nome de perfil ou só contém caracteres sem conteúdo. A consulta de atualização usava nome antes de pushName e substituía o nome conhecido pelo fallback. A renderização isolada da consulta real reproduziu o valor Cliente na atualização; não houve alteração de banco real.

O upsert mantém o nome armazenado quando pushName explícito está vazio. Nome informado, inclusive Cliente literal, continua atualizando; evento legado sem a propriedade pushName conserva a atualização por nome. Inserção de novo lead mantém o default Cliente. Campos de atendimento retornados, data de atualização e os demais dados seguem o contrato existente.

Aceitação: oito JUnit adicionais executam filtro exportado via Node e consultas reais em PostgreSQL descartável. Cobrem nome ausente/vazio/espaços/Unicode ignorável nos dois envelopes, preservação integral do cadastro (exceto atualizado_em), bot pausado, outros leads/histórico, nome informado com apóstrofo/emoji, Cliente literal, novo cadastro e entrada legada. Os 422 casos anteriores permanecem; total previsto 430. Conferir Actions/logs no PR #2. Sem runtime/item linking n8n, Evolution/WhatsApp/IA reais, migração, dependência nova ou envio externo. Reserva durável/reconciliação e n8n isolado continuam pendentes; mudanças fora da main.


## QA-BIA-046 — Recibo apenas invisível confirmava envio (24/12/2026)

Reproduzido no Code Enviar mensagem com HTTP fictício: seis IDs compostos só de espaços, controles, formatação ou Unicode ignorável eram aceitos como confirmação. A validação do ID agora exige conteúdo além dessas classes, mantendo a checagem existente de tipo, NUL, UTF-16, status e identidade. Um recibo sem conteúdo produz enviado=false e resultadoEnvio=indeterminado, conserva corpo bruto, requisição e correlação; não tenta novamente nem presume falha definitiva. IDs com conteúdo permanecem literais, inclusive caracteres ignoráveis acompanhados de texto e emoji.

Aceitação: seis casos parametrizados negativos e um positivo (quatro IDs) novos no JUnit, preservando os 430 casos/asserções anteriores; total previsto 437. Negativos comparam saída e chamada completas, exigem uma única tentativa fictícia e nenhum response confirmado. Sonda local executou o Code exportado: seis falsos sucessos antes, seis resultados indeterminados depois e quatro positivos idênticos; sintaxe de todos os Code aprovada. Conferir regressão Java/PostgreSQL integral e logs no Actions/PR #2. Só muda a guarda do recibo no remetente, além de testes e estes critérios; grafo/demais nós, schema/migrações, adaptadores e dependências preservados.

Limites: os adaptadores Node/HTTP fictício não executam runtime/nós/item linking n8n, Evolution, WhatsApp ou IA reais. PostgreSQL/JDBC da suíte é real descartável. Não comprova entrega externa ou exatamente uma vez; reserva durável/reconciliação e n8n isolado continuam pendentes. Sem dados/credenciais reais, envio externo, migração ou serviço novo. Branch fix/schema-timestamp, PR #2 para qa/test-automation, dependente do PR #1 ainda aberto; fora da main.


## QA-BIA-047 — Texto final apenas Unicode ignorável (25/12/2026)

A guarda final do remetente aceitava caracteres ignoráveis isolados como U+034F, U+FE0F e U+3164 e tentava HTTP. Reproduzido com o Code exportado e HTTP fictício, sem execução do grafo n8n. Agora a decisão de texto vazio inclui Default_Ignorable_Code_Point, como o filtro de entrada. Mensagem com conteúdo continua literal; não remove esses caracteres de texto, emoji ou URL válidos.

Aceitação: seis casos JUnit negativos (incluindo Markdown e mistura com espaços/formatação) exigem erro Texto da resposta vazio, zero chamadas e nenhum item; um positivo compara saída completa e texto enviado em quatro mensagens válidas. Preservados os 437 casos anteriores; total previsto 444. Sonda local reproduziu três tentativas antigas e três recusas depois, mantendo texto com conteúdo. Conferir Actions/logs no PR #2.

Limites: adaptadores Java/Node e HTTP fictício não executam runtime/item linking n8n, Evolution, WhatsApp ou IA reais. PostgreSQL da suíte é real descartável. Não comprova entrega externa ou exatamente uma vez; reserva durável/reconciliação e validação n8n isolada pendentes. Sem migração, dependência nova, dados reais ou envio externo. Branch fix/schema-timestamp para qa/test-automation, dependente do PR #1 aberto; fora da main.


## QA-BIA-048 — Destinatário com quebra de linha (26/12/2026)

O remetente removia quebras ao normalizar telefone e trim aceitava JID com quebra externa. Quatro separadores (LF, CR, U+2028 e U+2029) reproduziram tentativas HTTP fictícias com dígitos unidos. Agora destinatário com esses separadores é recusado antes do HTTP, sem fallback, normalização corretiva ou retry. Telefones formatados em uma linha conservam o contrato existente.

Aceitação: quatro casos JUnit parametrizados cobrem três posições/formas nos cinco aliases, incluindo primário inválido com fallback válido; exigem erro, zero chamadas e nenhum item. Os 444 casos anteriores ficam intactos, incluindo positivos de formatação/JID; 448 previstos. Sonda local executa o Code real com HTTP fictício; conferir Actions/logs no PR #2.

Limites: Java/Node não executam runtime/item linking n8n, Evolution/WhatsApp/IA reais. PostgreSQL da suíte é descartável real. Sem garantia de entrega ou exatamente uma vez; reserva durável/reconciliação e n8n isolado pendentes. Sem produção, migração, dependência ou envio externo. Branch fix/schema-timestamp para qa/test-automation, PR #1 aberto; fora da main.


## QA-BIA-049 — Destinatário false/zero selecionava fallback (27/12/2026)

A seleção por || tratava false e zero como ausência, podendo tentar HTTP para outro telefone. Agora seleciona o primeiro campo diferente de null/undefined/string vazia e valida o tipo antes do envio; false/zero são recusados sem fallback ou retry. Ausente, null e string vazia conservam o fallback textual. Não muda prioridade de aliases, formatação válida ou recibos.

Aceitação: dois JUnit parametrizados cobrem false/zero nos cinco aliases, com fallback posterior quando existe, exigindo zero chamadas/nenhum item; um positivo compara saída completa para ausência/null/vazio com telefone textual. Os 448 anteriores permanecem; 451 previstos. Sonda local do Code real reproduziu duas trocas de destinatário antes e duas recusas depois. Conferir Actions/logs no PR #2.

Limites: Java/Node e HTTP fictício não executam n8n/item linking, Evolution, WhatsApp ou IA reais. PostgreSQL da suíte é descartável real. Sem garantia de entrega/exatamente uma vez; reserva durável/reconciliação e n8n isolado pendentes. Sem migração, dependência nova, produção ou envio externo. Branch fix/schema-timestamp para qa/test-automation, PR #1 aberto; fora da main.


## QA-BIA-050 — Status explícito perdido no diagnóstico de falha (28/12/2026)

O catch do remetente usava || para erroStatus: statusCode=0 era omitido ou substituído por response.statusCode, como 503. A escolha agora usa a presença do campo primário, preservando seu valor literal inclusive zero/false/vazio/null; só consulta o status da resposta quando o primário está ausente. Não interpreta esses valores como status HTTP válido, recibo ou falha definitiva; enviado=false/resultadoEnvio=indeterminado e uma única tentativa permanecem.

Aceitação: quatro JUnit parametrizados com status falsy explícito, com/sem status alternativo, comparam saída completa e correlação; um positivo cobre status primário ausente e fallback literal. Os 451 anteriores e asserções ficam intactos, total previsto 456. Sonda do Code exportado/HTTP fictício reproduz perda/troca anterior e compara diagnósticos corrigidos. Conferir Actions/logs antes de declarar a suíte aprovada. Grafo/demais nós, schema/migrações, adaptadores e dependências preservados.

Limites: Java/Node com HTTP fictício não executam runtime/item linking n8n ou Evolution/WhatsApp/IA reais. PostgreSQL/JDBC da suíte é real descartável. Sem garantia de entrega/exatamente uma vez; reserva durável/reconciliação e n8n isolado continuam pendentes. Sem produção, envio externo, migração ou dependência nova. Branch fix/schema-timestamp para qa/test-automation, PR #2 dependente do PR #1 aberto; fora da main.


## QA-BIA-051 — Body nulo reaproveitava evento externo (29/12/2026)

Reproduzido no Code exportado: a seleção por ?? tratava body:null como body ausente e processava event/data externos, produzindo item apesar do envelope vazio. Agora a presença da propriedade body define a origem: body explícito inválido é descartado; apenas entrada sem body aceita o formato direto legado. Body válido tem prioridade integral, sem misturar campos externos.

Aceitação: seis casos JUnit com evento externo válido e body null/false/0/vazio/array/objeto vazio exigem itens e logs vazios, sem mutação; um positivo compara saída completa do evento direto e do body válido com campos externos conflitantes. Asserções e 456 casos anteriores preservados. Sonda local reproduziu o defeito anterior, aprovou oito verificações corrigidas e a sintaxe dos 12 Code; confirmar regressão integral no Actions antes de declarar aprovação.

Limites: testes do filtro executam somente o Code exportado com adaptador Node e dados fictícios, sem runtime/nós/item linking n8n, webhook HTTP, IA, Evolution ou WhatsApp reais. PostgreSQL da suíte é real descartável. Reserva durável/reconciliação e n8n isolado seguem pendentes. Sem produção, envio externo, dependência ou migração nova. PR #2 para qa/test-automation depende do PR #1 aberto; fora da main.


## QA-BIA-052 — Espaços estruturais na detecção de intenção (30/12/2026)

Frases de catálogo/lead Facebook com tabulação, quebra de linha ou espaços repetidos não correspondiam aos termos e caíam no atendimento geral. A projeção texto_normalizado agora reduz espaços consecutivos a um espaço; mensagem_atual e mensagem_detectada permanecem literais. Precedência das intenções, grafo e demais nós preservados.

Aceitação: seis novos JUnit executam o Code exportado com adaptador Node mínimo (três catálogo, dois Facebook e um geral literal), comparam saída completa/metadados e entrada intacta. Os 463 anteriores permanecem; 469 previstos, conferir Actions/logs. Sonda reproduziu cinco desvios e aprovou correção/preservação; sintaxe dos 12 Code aprovada.

Limites: não executa runtime/nós/item linking n8n, webhook, IA, Evolution ou WhatsApp reais. PostgreSQL da suíte é real descartável. Sem produção/envio externo, migração ou dependência nova. Reserva durável/reconciliação e n8n isolado seguem pendentes. Branch fix/schema-timestamp, PR #2 para qa/test-automation depende do #1 aberto; fora da main.


## QA-BIA-053 — Catálogo reconhecido dentro de verbos (31/12/2026)

A busca por substring catalogo classificava catalogou/descatalogou/recatalogou como pedido de catálogo. Agora esse termo exige palavra inteira, aceitando catálogo/catálogos após a normalização existente. Demais frases, precedência, mensagem literal, grafo e nós ficam preservados. Não representa compreensão geral de intenção.

Aceitação: seis JUnit novos usam o Code exportado e adaptador mínimo existente (três falsos positivos e três pedidos válidos), com saída completa/entrada preservada. Os 469 anteriores intactos; 475 previstos, conferir Actions/logs. Sonda reproduziu três desvios e verificou correção/três positivos; sintaxe dos 12 Code aprovada.

Limites: sem runtime/nós/item linking n8n, webhook, IA/Evolution/WhatsApp reais. PostgreSQL da suíte é descartável real. Reserva durável/reconciliação e n8n isolado continuam pendentes. Sem migração, dependência, produção ou envio externo. Branch fix/schema-timestamp para qa/test-automation, PR #2 depende do #1 aberto; fora da main.


## QA-BIA-054 — Pontuação concatenava palavras na saudação (01/01/2027)

A projeção textoSemPontuacao apagava pontuação em vez de separar palavras: Oi,bom dia!/Olá:tudo bem?/Bom dia;tudo bem! caíam no atendimento geral, enquanto b.o.m d.i.a e o.i viravam saudações ao juntar letras. Agora a pontuação prevista vira espaço antes da compactação existente. Mensagem original/detectada, texto_normalizado e precedência de catálogo/Facebook ficam preservados. Não é compreensão geral de intenção.

Aceitação: cinco JUnit parametrizados novos executam o Code exportado com o adaptador Node existente, comparam saída completa/metadados e entrada intacta. Os 475 anteriores e asserções permanecem; 480 previstos. Sonda local reproduz os cinco desvios e confere correção e positivos preservados; JSON/sintaxe de todos os Code aprovados. Conferir Actions/logs no PR #2.

Limites: não executa runtime/nós/item linking n8n, webhook, IA/Evolution/WhatsApp reais. PostgreSQL/JDBC da suíte é real descartável. Reserva durável/reconciliação e validação n8n isolada seguem pendentes. Sem produção, envio externo, migração ou dependência nova. Branch fix/schema-timestamp para qa/test-automation, dependente do PR #1 aberto; fora da main.
