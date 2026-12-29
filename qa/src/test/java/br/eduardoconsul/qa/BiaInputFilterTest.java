package br.eduardoconsul.qa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;

class BiaInputFilterTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static String code;

  @BeforeAll static void loadExportedFilter() throws Exception {
    JsonNode workflow = JSON.readTree(Files.readString(Path.of("../workflows/bia-atendimento.json")));
    for (JsonNode node : workflow.path("nodes")) {
      if ("Filtrar e Extrair Dados".equals(node.path("name").asText())) {
        assertEquals("n8n-nodes-base.code", node.path("type").asText());
        code = node.path("parameters").path("jsCode").asText();
      }
    }
    assertNotNull(code, "Filtro de entrada ausente no workflow");
    assertFalse(code.isBlank(), "Código do filtro vazio");
  }

  @ParameterizedTest(name = "extrai texto de {0}")
  @ValueSource(strings = {"conversation", "extended", "image", "video"})
  void extraiTextoEMetadadosDoPayloadReal(String channel) throws Exception {
    ObjectNode payload = validEvent();
    ObjectNode message = (ObjectNode) payload.path("data").path("message");
    message.removeAll();
    switch (channel) {
      case "conversation" -> message.put("conversation", "  Olá QA  ");
      case "extended" -> message.putObject("extendedTextMessage").put("text", "  Olá QA  ");
      case "image" -> message.putObject("imageMessage").put("caption", "  Olá QA  ");
      case "video" -> message.putObject("videoMessage").put("caption", "  Olá QA  ");
      default -> fail("Canal não definido na fixture");
    }
    JsonNode result = runFilter(JSON.createObjectNode().set("body", payload));
    assertEquals(1, result.size());
    JsonNode out = result.get(0).path("json");
    assertAll(
      () -> assertEquals("550000000001", out.path("numero").asText()),
      () -> assertEquals("Olá QA", out.path("mensagem").asText()),
      () -> assertEquals("Pessoa QA", out.path("nome").asText()),
      () -> assertEquals("Pessoa QA", out.path("pushName").asText()),
      () -> assertEquals("qa-message-1", out.path("messageId").asText()),
      () -> assertEquals("550000000001@s.whatsapp.net", out.path("remoteJid").asText()),
      () -> assertEquals(1700000000L, out.path("timestamp").asLong()),
      () -> assertEquals("2023-11-14T22:13:20.000Z", out.path("dataHora").asText())
    );
  }

  @Test void aceitaEventoDiretoEAplicaNomeETipoPadrao() throws Exception {
    ObjectNode payload = validEvent();
    ((ObjectNode) payload.path("data")).remove("pushName");
    JsonNode result = runFilter(payload);
    assertEquals(1, result.size());
    assertEquals("Cliente", result.get(0).path("json").path("nome").asText());
    assertEquals("desconhecido", result.get(0).path("json").path("tipoMensagem").asText());
  }

  @ParameterizedTest(name = "descarta {0}")
  @MethodSource("ignoredEvents")
  void descartaEventosSemGerarItensParaOsProximosNos(String reason, ObjectNode payload) throws Exception {
    assertEquals(0, runFilter(JSON.createObjectNode().set("body", payload)).size(), reason);
  }

  static Stream<Arguments> ignoredEvents() {
    ObjectNode own = validEvent();
    ((ObjectNode) own.path("data").path("key")).put("fromMe", true);
    ObjectNode empty = validEvent();
    ((ObjectNode) empty.path("data").path("message")).put("conversation", "   ");
    ObjectNode audio = validEvent();
    ObjectNode message = (ObjectNode) audio.path("data").path("message");
    message.removeAll();
    message.putObject("audioMessage").put("url", "https://example.invalid/qa");
    ObjectNode other = validEvent(); other.put("event", "connection.update");
    ObjectNode noData = validEvent(); noData.remove("data");
    return Stream.of(
      Arguments.of("mensagem própria", own),
      Arguments.of("status/broadcast", withJid("status@broadcast")),
      Arguments.of("grupo", withJid("550000000001@g.us")),
      Arguments.of("identificador lid", withJid("qa-contact@lid")),
      Arguments.of("JID de outro domínio", withJid("qa@example.test")),
      Arguments.of("texto vazio", empty),
      Arguments.of("áudio sem texto suportado", audio),
      Arguments.of("outro evento", other),
      Arguments.of("evento sem data", noData)
    );
  }

  @ParameterizedTest(name="descarta NUL em {0}")
  @ValueSource(strings={"conversation","extended","image","video","pushName","id","messageType"})
  void textoComNulNaoChegaAosNosDePersistencia(String field) throws Exception {
    ObjectNode event=validEvent();
    String invalid="Antes"+(char)0+"Depois";
    ObjectNode data=(ObjectNode)event.path("data");
    if (field.equals("id")) ((ObjectNode)data.path("key")).put("id",invalid);
    else if (field.equals("pushName")||field.equals("messageType")) data.put(field,invalid);
    else setTextChannel(data,field,invalid);
    JsonNode original=event.deepCopy();
    assertEquals(0,runFilter(event).size());
    assertEquals(0,runFilter(JSON.createObjectNode().set("body",event)).size());
    assertEquals(original,event,"Não corrige o ID/conteúdo silenciosamente nem altera a fixture");
  }

  @Test void preservaQuebrasTabulacaoApostrofosUnicodeEMetadadosSemNul() throws Exception {
    String text="Olá D'Ávila QA\nLinha\t😊",name="D'Ávila 😊 QA",id="qa'id-sem-nul",type="tipo'QA";
    for(String channel:new String[]{"conversation","extended","image","video"}) {
      ObjectNode event=validEvent(),data=(ObjectNode)event.path("data");
      setTextChannel(data,channel,"  "+text+"  ");
      data.put("pushName",name).put("messageType",type);((ObjectNode)data.path("key")).put("id",id);
      JsonNode original=event.deepCopy(),result=runFilter(JSON.createObjectNode().set("body",event));
      assertEquals(1,result.size());JsonNode row=result.get(0).path("json");
      assertEquals(text,row.path("mensagem").asText());assertEquals(name,row.path("nome").asText());
      assertEquals(name,row.path("pushName").asText());assertEquals(id,row.path("messageId").asText());
      assertEquals(type,row.path("tipoMensagem").asText());assertEquals("550000000001",row.path("numero").asText());
      assertEquals(1700000000L,row.path("timestamp").asLong());assertEquals(original,event);
    }
  }

  @ParameterizedTest(name="telefone acima do limite do histórico: {0} dígitos")
  @ValueSource(ints={21,40})
  void telefoneLongoNaoChegaAosNosDePersistenciaSemTruncar(int length) throws Exception {
    ObjectNode event=withJid("5".repeat(length)+"@s.whatsapp.net");
    JsonNode original=event.deepCopy();
    assertEquals(0,runFilter(event).size());
    assertEquals(0,runFilter(JSON.createObjectNode().set("body",event)).size());
    assertEquals(original,event,"Não trunca nem troca a identidade recebida");
  }

  @ParameterizedTest(name="compatibilidade do limite textual: {0} dígitos")
  @ValueSource(ints={1,20})
  void telefoneDentroDoLimitePreservaIdentidadeEMetadadosNosQuatroCanais(int length) throws Exception {
    String number="5".repeat(length),jid=number+"@s.whatsapp.net",text="Olá D'Ávila QA\nLinha\t😊";
    for(String channel:new String[]{"conversation","extended","image","video"}) {
      ObjectNode event=withJid(jid),data=(ObjectNode)event.path("data");
      setTextChannel(data,channel,"  "+text+"  ");data.put("messageType",channel);
      JsonNode original=event.deepCopy();
      for(JsonNode input:new JsonNode[]{event,JSON.createObjectNode().set("body",event)}) {
        JsonNode result=runFilter(input);assertEquals(1,result.size());JsonNode row=result.get(0).path("json");
        assertEquals(number,row.path("numero").asText());assertEquals(jid,row.path("remoteJid").asText());
        assertEquals(text,row.path("mensagem").asText());assertEquals("Pessoa QA",row.path("nome").asText());
        assertEquals("Pessoa QA",row.path("pushName").asText());assertEquals("qa-message-1",row.path("messageId").asText());
        assertEquals(channel,row.path("tipoMensagem").asText());assertEquals(1700000000L,row.path("timestamp").asLong());
        assertEquals("2023-11-14T22:13:20.000Z",row.path("dataHora").asText());
      }
      assertEquals(original,event);
    }
  }


  @ParameterizedTest(name="surrogate UTF-16 isolado: {0}")
  @ValueSource(ints={0xD800,0xDC00})
  void textoUnicodeIncompletoNaoChegaAPersistenciaSemReparo(int unit) throws Exception {
    String surrogate=String.valueOf((char)unit);
    for(String invalid:new String[]{surrogate+"QA","Antes"+surrogate+"Depois","QA"+surrogate}) {
      for(String field:new String[]{"conversation","extended","image","video","pushName","id","messageType"}) {
        ObjectNode event=validEvent(),data=(ObjectNode)event.path("data");
        if(field.equals("id"))((ObjectNode)data.path("key")).put("id",invalid);
        else if(field.equals("pushName")||field.equals("messageType"))data.put(field,invalid);
        else setTextChannel(data,field,invalid);
        JsonNode original=event.deepCopy();
        assertEquals(0,runFilter(event).size(),field+" não pode produzir texto reparado silenciosamente");
        assertEquals(0,runFilter(JSON.createObjectNode().set("body",event)).size(),field);
        assertEquals(original,event,"Não altera identidade/conteúdo da fixture");
      }
    }
  }

  @Test void paresUnicodeCompletosPreservamEmojisELimitesNosQuatroCanais() throws Exception {
    for(String unicode:new String[]{"😊","𐀀","􏿿","😊😊"}) {
      String text=unicode+" D'Ávila QA\nLinha\t"+unicode,name=unicode+" Pessoa QA",id="qa-"+unicode,type="tipo-"+unicode;
      for(String channel:new String[]{"conversation","extended","image","video"}) {
        ObjectNode event=validEvent(),data=(ObjectNode)event.path("data");
        setTextChannel(data,channel,"  "+text+"  ");data.put("pushName",name).put("messageType",type);
        ((ObjectNode)data.path("key")).put("id",id);JsonNode original=event.deepCopy();
        for(JsonNode input:new JsonNode[]{event,JSON.createObjectNode().set("body",event)}) {
          JsonNode result=runFilter(input);assertEquals(1,result.size());JsonNode row=result.get(0).path("json");
          assertEquals(text,row.path("mensagem").asText());assertEquals(name,row.path("nome").asText());
          assertEquals(name,row.path("pushName").asText());assertEquals(id,row.path("messageId").asText());
          assertEquals(type,row.path("tipoMensagem").asText());assertEquals("550000000001",row.path("numero").asText());
          assertEquals("550000000001@s.whatsapp.net",row.path("remoteJid").asText());
          assertEquals(1700000000L,row.path("timestamp").asLong());assertEquals("2023-11-14T22:13:20.000Z",row.path("dataHora").asText());
        }
        assertEquals(original,event);
      }
    }
  }

  private static void setTextChannel(ObjectNode data,String channel,String text) {
    ObjectNode message=(ObjectNode)data.path("message");message.removeAll();
    switch(channel) {
      case "conversation" -> message.put("conversation",text);
      case "extended" -> message.putObject("extendedTextMessage").put("text",text);
      case "image" -> message.putObject("imageMessage").put("caption",text);
      case "video" -> message.putObject("videoMessage").put("caption",text);
      default -> fail("Canal QA desconhecido");
    }
  }

  private static ObjectNode validEvent() {
    ObjectNode event = JSON.createObjectNode().put("event", "messages.upsert");
    ObjectNode data = event.putObject("data");
    data.putObject("key").put("fromMe", false).put("remoteJid", "550000000001@s.whatsapp.net").put("id", "qa-message-1");
    data.putObject("message").put("conversation", "  Olá QA  ");
    data.put("pushName", "Pessoa QA").put("messageTimestamp", 1700000000L);
    return event;
  }

  @ParameterizedTest(name = "rejeita entrada malformada: {0}")
  @MethodSource("invalidEvents")
  void rejeitaEntradaMalformadaSemLancarExcecaoOuGerarSaida(String reason, JsonNode input) throws Exception {
    assertEquals(0, runFilter(input).size(), reason);
  }

  static Stream<Arguments> invalidEvents() {
    var nodes = JSON.getNodeFactory();
    return Stream.of(
      Arguments.of("entrada nula", nodes.nullNode()),
      Arguments.of("entrada textual", nodes.textNode("QA")),
      Arguments.of("body em array", JSON.createObjectNode().set("body", JSON.createArrayNode())),
      Arguments.of("data numérico", withDataValue(null, nodes.numberNode(123))),
      Arguments.of("data em array", withDataValue(null, JSON.createArrayNode())),
      Arguments.of("key numérica", withDataValue("key", nodes.numberNode(123))),
      Arguments.of("key em array", withDataValue("key", JSON.createArrayNode())),
      Arguments.of("message textual", withDataValue("message", nodes.textNode("QA"))),
      Arguments.of("JID numérico", withKeyValue("remoteJid", nodes.numberNode(123))),
      Arguments.of("JID em objeto", withKeyValue("remoteJid", JSON.createObjectNode())),
      Arguments.of("texto numérico", withConversation(nodes.numberNode(123))),
      Arguments.of("texto em objeto", withConversation(JSON.createObjectNode())),
      Arguments.of("timestamp não numérico", withDataValue("messageTimestamp", nodes.textNode("invalido"))),
      Arguments.of("timestamp fora do intervalo de Date", withDataValue("messageTimestamp", nodes.numberNode(1e30))),
      Arguments.of("timestamp em objeto", withDataValue("messageTimestamp", JSON.createObjectNode())),
      Arguments.of("timestamp vazio", withDataValue("messageTimestamp", nodes.textNode("   "))),
      Arguments.of("JID sem número", withJid("@s.whatsapp.net")),
      Arguments.of("JID com sufixo de outro domínio", withJid("550000000001@s.whatsapp.net.example.test")),
      Arguments.of("JID com prefixo textual", withJid("qa550000000001@s.whatsapp.net")),
      Arguments.of("fromMe textual", withKeyValue("fromMe", nodes.textNode("true"))),
      Arguments.of("pushName em objeto", withDataValue("pushName", JSON.createObjectNode())),
      Arguments.of("messageId em array", withKeyValue("id", JSON.createArrayNode())),
      Arguments.of("tipo numérico", withDataValue("messageType", nodes.numberNode(123)))
    );
  }

  @Test void preservaTimestampNumericoEmTextoNormalizandoParaNumero() throws Exception {
    ObjectNode event = withDataValue("messageTimestamp", JSON.getNodeFactory().textNode("1700000000"));
    JsonNode result = runFilter(event);
    assertEquals(1, result.size());
    JsonNode output = result.get(0).path("json");
    assertTrue(output.path("timestamp").isNumber());
    assertEquals(1700000000L, output.path("timestamp").asLong());
    assertEquals("2023-11-14T22:13:20.000Z", output.path("dataHora").asText());
    assertEquals("Olá QA", output.path("mensagem").asText());
  }

  private static ObjectNode withDataValue(String field, JsonNode value) {
    ObjectNode event = validEvent();
    if (field == null) event.set("data", value);
    else ((ObjectNode) event.path("data")).set(field, value);
    return event;
  }

  private static ObjectNode withKeyValue(String field, JsonNode value) {
    ObjectNode event = validEvent();
    ((ObjectNode) event.path("data").path("key")).set(field, value);
    return event;
  }

  private static ObjectNode withConversation(JsonNode value) {
    ObjectNode event = validEvent();
    ((ObjectNode) event.path("data").path("message")).set("conversation", value);
    return event;
  }

  private static ObjectNode withJid(String jid) {
    ObjectNode event = validEvent();
    ((ObjectNode) event.path("data").path("key")).put("remoteJid", jid);
    return event;
  }

  private static JsonNode runFilter(JsonNode input) throws Exception {
    JsonNode result = executeFilter(input, false);
    assertTrue(result.isArray(), "Filtro deve retornar array: " + result);
    return result;
  }

  private static JsonNode executeFilter(JsonNode input, boolean captureLogs) throws Exception {
    // No n8n server or external service: only the exported filter and fictitious input.
    Process process = new ProcessBuilder("node", "support/input-filter.cjs").redirectErrorStream(true).start();
    try {
      try (var stdin = process.getOutputStream()) {
        stdin.write(JSON.writeValueAsBytes(Map.of("code", code, "input", input, "captureLogs", captureLogs)));
      }
      assertTrue(process.waitFor(10, TimeUnit.SECONDS), "Processo do filtro excedeu 10 segundos");
      String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      assertEquals(0, process.exitValue(), "Falha ao executar filtro exportado: " + output);
      return JSON.readTree(output);
    } finally {
      if (process.isAlive()) process.destroyForcibly();
    }
  }

  @ParameterizedTest(name="entrada sem conteúdo visível em {0}")
  @ValueSource(strings={"conversation","extended","image","video"})
  void formatacaoOuControlesSozinhosNaoGeramItemDeAtendimento(String channel) throws Exception {
    for(String text:new String[]{
      "\u200B","\u200C","\u200D","\u200E\u200F","\u202E","\u2066\u2069","\u00AD",
      String.valueOf((char)1)+(char)7,
      (" \t\n\u200B\u2060"+(char)1+" ").repeat(100)}) {
      ObjectNode event=validEvent(),data=(ObjectNode)event.path("data");
      setTextChannel(data,channel,text);
      JsonNode original=event.deepCopy();
      for(JsonNode input:new JsonNode[]{event,JSON.createObjectNode().set("body",event)}) {
        assertEquals(0,runFilter(input).size(),"Sem item para SQL/contexto/IA; canal="+channel);
      }
      assertEquals(original,event,"Não sanitiza texto nem altera identidade/metadados");
    }
  }

  @Test void formatacaoComTextoOuEmojiPreservaConteudoEMetadadosNosQuatroCanais() throws Exception {
    String name="Pessoa\u200B QA",id="qa-id\u200B",type="tipo\u200BQA";
    for(String text:new String[]{"👩‍💻","A\u200CB","\u2066Texto QA\u2069","Olá D'Ávila QA\nLinha\t😊"}) {
      for(String channel:new String[]{"conversation","extended","image","video"}) {
        ObjectNode event=validEvent(),data=(ObjectNode)event.path("data");
        setTextChannel(data,channel,"  "+text+"  ");
        data.put("pushName",name).put("messageType",type);((ObjectNode)data.path("key")).put("id",id);
        JsonNode original=event.deepCopy();
        ObjectNode expected=JSON.createObjectNode().put("numero","550000000001").put("nome",name)
          .put("pushName",name).put("mensagem",text).put("remoteJid","550000000001@s.whatsapp.net")
          .put("messageId",id).put("tipoMensagem",type).put("timestamp",1700000000)
          .put("dataHora","2023-11-14T22:13:20.000Z");
        for(JsonNode input:new JsonNode[]{event,JSON.createObjectNode().set("body",event)}) {
          JsonNode result=runFilter(input);assertEquals(1,result.size());
          assertEquals(expected,result.get(0).path("json"),"Somente trim externo; conteúdo/metadados literais");
        }
        assertEquals(original,event);
      }
    }
  }


  @ParameterizedTest
  @ValueSource(strings = {"0x6553f100", " 0X10 ", "0b101", " 0B11 ", "0o10", " 0O11 "})
  void rejeitaTimestampTextualEmOutraBase(String timestamp) throws Exception {
    ObjectNode event = withDataValue("messageTimestamp", JSON.getNodeFactory().textNode(timestamp));
    assertEquals(0, runFilter(event).size());
    assertEquals(0, runFilter(JSON.createObjectNode().set("body", event)).size());
  }

  @Test void preservaSegundosDecimaisNumericosETextuais() throws Exception {
    JsonNode expected = runFilter(withDataValue("messageTimestamp", JSON.getNodeFactory().numberNode(1700000000.125)));
    assertEquals(1, expected.size());
    assertEquals(1700000000.125, expected.get(0).path("json").path("timestamp").asDouble());
    assertEquals("2023-11-14T22:13:20.125Z", expected.get(0).path("json").path("dataHora").asText());
    for (String timestamp : new String[]{"1700000000.125", " +1700000000.125 ", "1.700000000125e9"}) {
      ObjectNode event = withDataValue("messageTimestamp", JSON.getNodeFactory().textNode(timestamp));
      assertEquals(expected, runFilter(event));
      assertEquals(expected, runFilter(JSON.createObjectNode().set("body", event)));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {" ", " \t\n ", "\u00A0", "\u200B\u2060", "\u001F", " \u200B\t "})
  void rejeitaIdNaoVazioCompostoApenasDeCaracteresInvisiveis(String messageId) throws Exception {
    ObjectNode event = withKeyValue("id", JSON.getNodeFactory().textNode(messageId));
    assertEquals(0, runFilter(event).size());
    assertEquals(0, runFilter(JSON.createObjectNode().set("body", event)).size());
  }

  @Test void preservaIdAusenteVazioOuComConteudoLiteral() throws Exception {
    ObjectNode withoutId = validEvent();
    ((ObjectNode) withoutId.path("data").path("key")).remove("id");
    ObjectNode emptyId = withKeyValue("id", JSON.getNodeFactory().textNode(""));
    String literalId = " id\u200B-QA \t";
    ObjectNode literal = withKeyValue("id", JSON.getNodeFactory().textNode(literalId));

    for (ObjectNode event : new ObjectNode[]{withoutId, emptyId, literal}) {
      JsonNode result = runFilter(event);
      assertEquals(1, result.size());
      assertEquals(event == literal ? literalId : "", result.get(0).path("json").path("messageId").asText());
      assertEquals(result, runFilter(JSON.createObjectNode().set("body", event)));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"extended", "image", "video"})
  void recuperaTextoSuportadoDepoisDeCamposSemConteudo(String channel) throws Exception {
    ObjectNode event = validEvent();
    ObjectNode data = (ObjectNode) event.path("data");
    ObjectNode message = (ObjectNode) data.path("message");
    message.put("conversation", " \t");
    message.putObject("extendedTextMessage").put("text", "\u200B");
    message.putObject("imageMessage").put("caption", "");
    switch (channel) {
      case "extended" -> ((ObjectNode) message.path("extendedTextMessage")).put("text", "  Legenda QA 👩‍💻  ");
      case "image" -> ((ObjectNode) message.path("imageMessage")).put("caption", "  Legenda QA 👩‍💻  ");
      case "video" -> message.putObject("videoMessage").put("caption", "  Legenda QA 👩‍💻  ");
      default -> fail("Canal QA desconhecido");
    }

    ObjectNode expectedEvent = validEvent();
    setTextChannel((ObjectNode) expectedEvent.path("data"), channel, "Legenda QA 👩‍💻");
    JsonNode expected = runFilter(expectedEvent);
    assertEquals(1, expected.size());
    assertEquals(expected, runFilter(event));
    assertEquals(expected, runFilter(JSON.createObjectNode().set("body", event)));
  }

  @Test void preservaPrioridadeERecusaCampoInvalidoAntesDeLegenda() throws Exception {
    ObjectNode event = validEvent();
    JsonNode expected = runFilter(event);
    ObjectNode data = (ObjectNode) event.path("data");
    ObjectNode message = (ObjectNode) data.path("message");
    message.putObject("imageMessage").put("caption", "Legenda secundaria QA");
    assertEquals(expected, runFilter(event));
    for (JsonNode invalid : new JsonNode[]{JSON.getNodeFactory().numberNode(42),
        JSON.getNodeFactory().textNode(String.valueOf((char) 0))}) {
      message.set("conversation", invalid);
      assertEquals(0, runFilter(event).size());
      assertEquals(0, runFilter(JSON.createObjectNode().set("body", event)).size());
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"\u034F", "\uFE0F", "\u3164"})
  void caracteresUnicodeIgnoraveisSozinhosNaoGeramTextoOuIdentidade(String invisible) throws Exception {
    ObjectNode textEvent = validEvent();
    setTextChannel((ObjectNode) textEvent.path("data"), "conversation", " " + invisible + " ");
    ObjectNode idEvent = withKeyValue("id", JSON.getNodeFactory().textNode(invisible));
    for (ObjectNode event : new ObjectNode[]{textEvent, idEvent}) {
      assertEquals(0, runFilter(event).size());
      assertEquals(0, runFilter(JSON.createObjectNode().set("body", event)).size());
    }
  }

  @Test void seletorDeVariacaoPreservaEmojiEPermiteUsarLegendaAposCampoVazio() throws Exception {
    ObjectNode event = validEvent();
    ObjectNode message = (ObjectNode) event.path("data").path("message");
    message.put("conversation", "\uFE0F");
    message.putObject("imageMessage").put("caption", "  Café ☕\uFE0F  ");
    ((ObjectNode) event.path("data").path("key")).put("id", "qa\u034F-id");

    for (JsonNode input : new JsonNode[]{event, JSON.createObjectNode().set("body", event)}) {
      JsonNode result = runFilter(input);
      assertEquals(1, result.size());
      JsonNode output = result.get(0).path("json");
      assertEquals("Café ☕\uFE0F", output.path("mensagem").asText());
      assertEquals("qa\u034F-id", output.path("messageId").asText());
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {" ", " \t\n ", "\u200B\u2060", "\uFE0F", "\u001F"})
  void trataNomeSemConteudoComoAusenteSemDescartarMensagem(String pushName) throws Exception {
    ObjectNode semNome = validEvent();
    ((ObjectNode) semNome.path("data")).remove("pushName");
    JsonNode expected = runFilter(semNome);
    assertEquals(1, expected.size());
    assertEquals("Cliente", expected.get(0).path("json").path("nome").asText());
    assertEquals("", expected.get(0).path("json").path("pushName").asText());

    ObjectNode event = withDataValue("pushName", JSON.getNodeFactory().textNode(pushName));
    assertEquals(expected, runFilter(event));
    assertEquals(expected, runFilter(JSON.createObjectNode().set("body", event)));
  }

  @Test void preservaNomeComConteudoLiteralECaracteresIgnoraveis() throws Exception {
    String name = "  Café ☕\uFE0F QA\u200B  ";
    ObjectNode event = withDataValue("pushName", JSON.getNodeFactory().textNode(name));
    JsonNode result = runFilter(event);
    assertEquals(1, result.size());
    assertEquals(name, result.get(0).path("json").path("nome").asText());
    assertEquals(name, result.get(0).path("json").path("pushName").asText());
    assertEquals(result, runFilter(JSON.createObjectNode().set("body", event)));
  }

  @ParameterizedTest
  @MethodSource("rejectedJidDiagnostics")
  void diagnosticoDeJidRecusadoNaoIncluiIdentificador(String jid, String diagnostic) throws Exception {
    ObjectNode event = withKeyValue("remoteJid", JSON.getNodeFactory().textNode(jid));
    for (JsonNode input : new JsonNode[]{event, JSON.createObjectNode().set("body", event)}) {
      JsonNode result = executeFilter(input, true);
      assertEquals(JSON.createArrayNode(), result.path("items"));
      assertEquals(JSON.createArrayNode().add(diagnostic), result.path("logs"));
    }
  }

  static Stream<Arguments> rejectedJidDiagnostics() {
    return Stream.of(
      Arguments.of("550000000001@lid", "[LID BLOQUEADO]"),
      Arguments.of("550000000002@example.invalid", "[JID INVÁLIDO]"),
      Arguments.of("123456789012345678901@s.whatsapp.net", "[JID INVÁLIDO]"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", " \t\n ", "\u200B\u2060", "\uFE0F"})
  void tipoSemConteudoUsaPadraoSemDescartarMensagem(String type) throws Exception {
    ObjectNode absent = validEvent();
    ((ObjectNode) absent.path("data")).remove("messageType");
    JsonNode expected = runFilter(absent);
    assertEquals(1, expected.size());
    assertEquals("desconhecido", expected.get(0).path("json").path("tipoMensagem").asText());
    ObjectNode event = withDataValue("messageType", JSON.getNodeFactory().textNode(type));
    assertEquals(expected, runFilter(event));
    assertEquals(expected, runFilter(JSON.createObjectNode().set("body", event)));
  }

  @Test void tipoComConteudoPermaneceLiteral() throws Exception {
    String type = " custom\u200B-QA ";
    ObjectNode event = withDataValue("messageType", JSON.getNodeFactory().textNode(type));
    JsonNode result = runFilter(event);
    assertEquals(1, result.size());
    assertEquals(type, result.get(0).path("json").path("tipoMensagem").asText());
    assertEquals(result, runFilter(JSON.createObjectNode().set("body", event)));
  }
  @ParameterizedTest(name = "body explícito inválido não usa evento externo: {0}")
  @ValueSource(strings = {"null", "false", "0", "\"\"", "[]", "{}"})
  void bodyExplicitoInvalidoNaoReaproveitaMetadadosExternos(String bodyJson) throws Exception {
    ObjectNode input = validEvent();
    input.set("body", JSON.readTree(bodyJson));
    JsonNode original = input.deepCopy();
    JsonNode result = executeFilter(input, true);
    assertEquals(JSON.createArrayNode(), result.path("items"), "Sem item para persistência, IA ou envio");
    assertEquals(JSON.createArrayNode(), result.path("logs"), "Sem exposição dos campos externos");
    assertEquals(original, input);
  }

  @Test void bodyValidoTemPrioridadeSemMisturarCamposDoEventoExterno() throws Exception {
    ObjectNode event = validEvent();
    JsonNode expected = runFilter(event);
    assertEquals(1, expected.size(), "Evento direto sem body continua aceito");
    ObjectNode input = validEvent();
    ((ObjectNode) input.path("data").path("message")).put("conversation", "Metadado externo QA");
    ((ObjectNode) input.path("data").path("key")).put("id", "qa-externo");
    input.set("body", event);
    JsonNode original = input.deepCopy();
    assertEquals(expected, runFilter(input), "Toda a saída deve vir do body, sem misturar identidades");
    assertEquals(original, input);
  }

}
