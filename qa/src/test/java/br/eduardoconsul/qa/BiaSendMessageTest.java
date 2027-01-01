package br.eduardoconsul.qa;

import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class BiaSendMessageTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static String code;

  @BeforeAll static void loadSender() throws Exception {
    for (JsonNode node : JSON.readTree(Path.of("../workflows/bia-atendimento.json").toFile()).path("nodes"))
      if (node.path("name").asText().equals("Enviar mensagem")) code = node.path("parameters").path("jsCode").asText();
    assertNotNull(code); assertFalse(code.isBlank());
  }

  @Test void sucessoMarcaEnvioEPreservaPayloadNormalizado() throws Exception {
    var input = Map.of("numero", "550000000001", "textoResposta", "  Resposta QA  ", "mensagem", "Entrada QA", "message_id_atual", "qa-1");
    JsonNode out = run(input, Map.of("response", Map.of("key", Map.of("id", "qa-sent"))));
    assertFalse(out.has("error")); assertEquals(1, out.path("result").size());
    JsonNode row = out.path("result").get(0).path("json");
    assertTrue(row.path("enviado").isBoolean()); assertTrue(row.path("enviado").asBoolean());
    assertEquals("Resposta QA", row.path("textoResposta").asText());
    assertEquals("Entrada QA", row.path("mensagem").asText());
    assertEquals("qa-1", row.path("message_id_atual").asText());
    assertEquals("qa-sent", row.path("response").path("key").path("id").asText());
    assertRequest(out);
    assertEquals("Resposta QA", out.path("calls").get(0).path("body").path("text").asText());
  }

  @ParameterizedTest
  @CsvSource({"Serviço indisponível QA,503", "Timeout fictício QA,0"})
  void falhaRetornaFalseEInformacaoParaInspecao(String error, int status) throws Exception {
    JsonNode out = run(Map.of("numero", "550000000001", "textoResposta", "Resposta QA", "message_id_atual", "qa-error"),
      Map.of("error", error, "status", status));
    assertFalse(out.has("error")); assertEquals(1, out.path("result").size());
    JsonNode row = out.path("result").get(0).path("json");
    assertTrue(row.path("enviado").isBoolean()); assertFalse(row.path("enviado").asBoolean());
    assertEquals(error, row.path("erroMensagem").asText());
    if (status != 0) assertEquals(status, row.path("erroStatus").asInt());
    assertEquals("qa-error", row.path("message_id_atual").asText());
    assertEquals("Resposta QA", row.path("textoResposta").asText());
    assertRequest(out);
  }

  @Test void respostaAusenteNaoTentaEnviar() throws Exception {
    JsonNode out = run(Map.of("numero", "550000000001"), Map.of());
    assertEquals(0, out.path("result").size()); assertEquals(0, out.path("calls").size());
  }

  @Test void numeroAusenteFalhaAntesDoHttp() throws Exception {
    JsonNode out = run(Map.of("textoResposta", "Resposta QA"), Map.of());
    assertTrue(out.path("error").path("message").asText().contains("Número não encontrado"));
    assertEquals(0, out.path("calls").size());
  }

  @Test void textoVazioAposLimpezaFalhaAntesDoHttp() throws Exception {
    JsonNode out = run(Map.of("numero", "550000000001", "textoResposta", "   "), Map.of());
    assertEquals("Texto da resposta vazio", out.path("error").path("message").asText());
    assertEquals(0, out.path("calls").size());
  }

  @ParameterizedTest(name="recibo incompatível: {0}")
  @ValueSource(strings={"null","{}","[]","true","\"QA\"","{\"key\":{}}","{\"key\":{\"id\":\"\"}}",
    "{\"key\":{\"id\":\"   \"}}","{\"key\":{\"id\":42}}","{\"key\":[]}",
    "{\"key\":{\"id\":\"qa\"},\"status\":\"ERROR\"}","{\"key\":{\"id\":\"qa\"},\"status\":400}",
    "{\"key\":{\"id\":\"qa\"},\"error\":\"Falha QA\"}","{\"key\":{\"id\":\"qa\"},\"status\":0}"})
  void respostaResolvidaSemConfirmacaoNaoMarcaEnvioComoSucesso(String json) throws Exception {
    JsonNode response=JSON.readTree(json);
    var data=Map.of("numero","550000000001","textoResposta","  Resposta QA  ","message_id_atual","qa-receipt","mensagem_origem_id",7);
    JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("response",response));
    assertFalse(out.has("error")); assertEquals(1,out.path("result").size()); assertRequest(out);
    JsonNode row=out.path("result").get(0).path("json");
    assertTrue(row.path("enviado").isBoolean()); assertFalse(row.path("enviado").asBoolean());
    assertEquals("indeterminado",row.path("resultadoEnvio").asText());
    assertEquals("Resposta da Evolution sem confirmação válida de envio",row.path("erroMensagem").asText());
    assertEquals(response,row.path("erroBody"),"Preserva corpo recebido para inspeção, sem presumir falha definitiva");
    assertEquals("qa-receipt",row.path("message_id_atual").asText()); assertEquals(7,row.path("mensagem_origem_id").asInt());
    assertEquals("Resposta QA",row.path("textoResposta").asText());
    assertEquals("Resposta QA",out.path("calls").get(0).path("body").path("text").asText());
  }

  @ParameterizedTest(name="recibo com ID e status: {0}")
  @ValueSource(strings={"PENDING","SERVER_ACK","DELIVERY_ACK","READ","PLAYED"})
  void reciboIdentificadoPreservaStatusSemConfundirComEntrega(String status) throws Exception {
    var response=Map.of("key",Map.of("id","qa-sent","fromMe",true,"remoteJid","550000000001@s.whatsapp.net"),"status",status);
    JsonNode out=run(Map.of("numero","550000000001","textoResposta","Resposta QA"),Map.of("response",response));
    assertFalse(out.has("error")); assertRequest(out); assertEquals(1,out.path("result").size());
    JsonNode row=out.path("result").get(0).path("json"); assertTrue(row.path("enviado").asBoolean());
    assertEquals(JSON.valueToTree(response),row.path("response"));
  }

  @ParameterizedTest(name="identidade contraditória do recibo: {0}")
  @ValueSource(strings={
    "{\"id\":\"qa-id\",\"fromMe\":false}",
    "{\"id\":\"qa-id\",\"fromMe\":\"true\"}",
    "{\"id\":\"qa-id\",\"fromMe\":null}",
    "{\"id\":\"qa-id\",\"remoteJid\":\"550000000099@s.whatsapp.net\"}",
    "{\"id\":\"qa-id\",\"remoteJid\":550000000001}",
    "{\"id\":\"qa-id\",\"remoteJid\":null}",
    "{\"id\":\"qa-id\",\"remoteJid\":\"\"}",
    "{\"id\":\"qa-id\",\"remoteJid\":\"550000000001@lid\"}",
    "{\"id\":\"qa-id\",\"remoteJid\":\"550000000001@g.us\"}"
  })
  void reciboComIdentidadeIncompativelNaoConfirmaEnvio(String keyJson) throws Exception {
    JsonNode response=JSON.createObjectNode().set("key",JSON.readTree(keyJson));
    var data=Map.of("numero","550000000001","textoResposta","  Resposta QA  ","mensagem_origem_id",7,"message_id_atual","qa-input");
    JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("response",response));
    assertFalse(out.has("error")); assertRequest(out); assertEquals(1,out.path("result").size());
    JsonNode row=out.path("result").get(0).path("json");
    assertTrue(row.path("enviado").isBoolean()); assertFalse(row.path("enviado").asBoolean());
    assertEquals("indeterminado",row.path("resultadoEnvio").asText());
    assertEquals("Resposta da Evolution sem confirmação válida de envio",row.path("erroMensagem").asText());
    assertEquals(response,row.path("erroBody"),"Preserva o recibo contraditório para reconciliação, sem retry");
    assertEquals("550000000001",row.path("numero").asText()); assertEquals(7,row.path("mensagem_origem_id").asInt());
    assertEquals("qa-input",row.path("message_id_atual").asText()); assertEquals("Resposta QA",row.path("textoResposta").asText());
    assertFalse(row.has("response"),"Recibo incompatível não entra no campo de resposta confirmada");
  }

  @ParameterizedTest(name="metadado opcional coerente: {0}")
  @ValueSource(strings={"{\"id\":\"qa-id\",\"fromMe\":true}",
    "{\"id\":\"qa-id\",\"remoteJid\":\"550000000001@s.whatsapp.net\"}"})
  void reciboPreservaCompatibilidadeComMetadadosOpcionais(String keyJson) throws Exception {
    JsonNode response=JSON.createObjectNode().set("key",JSON.readTree(keyJson));
    JsonNode out=run(Map.of("numero","550000000001","textoResposta","Resposta QA"),Map.of("response",response));
    assertFalse(out.has("error")); assertRequest(out); assertEquals(1,out.path("result").size());
    JsonNode row=out.path("result").get(0).path("json");
    assertTrue(row.path("enviado").isBoolean()); assertTrue(row.path("enviado").asBoolean());
    assertEquals(response,row.path("response"));
  }

  @ParameterizedTest(name="status opcional incompatível: {0}")
  @ValueSource(strings={"null","false","true","-1","6","1.5","{}","[]",
    "\"\"","\"UNKNOWN\"","\"400\"","\"1\"","\"pending\"","\" PENDING \""})
  void statusOpcionalInvalidoMantemResultadoIndeterminado(String statusJson) throws Exception {
    var response=JSON.createObjectNode();
    response.set("key",JSON.valueToTree(Map.of("id","qa-status","fromMe",true,"remoteJid","550000000001@s.whatsapp.net")));
    response.set("status",JSON.readTree(statusJson));
    var data=Map.of("numero","550000000001","textoResposta","  Resposta QA  ","mensagem_origem_id",7,"message_id_atual","qa-status-input");
    JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("response",response));
    assertFalse(out.has("error")); assertRequest(out); assertEquals(1,out.path("result").size());
    JsonNode row=out.path("result").get(0).path("json");
    assertTrue(row.path("enviado").isBoolean()); assertFalse(row.path("enviado").asBoolean());
    assertEquals("indeterminado",row.path("resultadoEnvio").asText());
    assertEquals("Resposta da Evolution sem confirmação válida de envio",row.path("erroMensagem").asText());
    assertEquals(response,row.path("erroBody")); assertFalse(row.has("response"));
    assertEquals("550000000001",row.path("numero").asText());
    assertEquals(7,row.path("mensagem_origem_id").asInt()); assertEquals("qa-status-input",row.path("message_id_atual").asText());
    assertEquals("Resposta QA",row.path("textoResposta").asText());
    assertEquals("Resposta QA",out.path("calls").get(0).path("body").path("text").asText());
  }

  @ParameterizedTest(name="status numérico conhecido: {0}")
  @ValueSource(ints={1,2,3,4,5})
  void statusNumericoConhecidoPreservaReciboSemAfirmarEntrega(int status) throws Exception {
    var response=Map.of("key",Map.of("id","qa-status","fromMe",true,"remoteJid","550000000001@s.whatsapp.net"),"status",status);
    JsonNode out=run(Map.of("numero","550000000001","textoResposta","Resposta QA"),Map.of("response",response));
    assertFalse(out.has("error")); assertRequest(out); assertEquals(1,out.path("result").size());
    JsonNode row=out.path("result").get(0).path("json");
    assertTrue(row.path("enviado").isBoolean()); assertTrue(row.path("enviado").asBoolean());
    assertEquals(JSON.valueToTree(response),row.path("response"));
  }

  @ParameterizedTest(name="rejeição HTTP sem Error: {0}")
  @ValueSource(strings={"null","false","0","\"Falha textual QA\"","\"  \"","{}",
    "{\"message\":false}","{\"message\":\"\"}","{\"message\":\"  \"}","{\"message\":42}"})
  void rejeicaoNaoPadronizadaRetornaDiagnosticoSemLancarOuRepetir(String failureJson) throws Exception {
    JsonNode failure=JSON.readTree(failureJson);
    var data=Map.of("numero","550000000001","textoResposta","  Resposta QA  ","mensagem_origem_id",7,"message_id_atual","qa-throw");
    JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("throwValue",failure));
    assertFalse(out.has("error")); assertRequest(out); assertEquals(1,out.path("result").size());
    JsonNode row=out.path("result").get(0).path("json");
    assertTrue(row.path("enviado").isBoolean()); assertFalse(row.path("enviado").asBoolean());
    assertEquals("indeterminado",row.path("resultadoEnvio").asText());
    String message=failure.isTextual()&&!failure.asText().isBlank()?failure.asText():"Falha ao solicitar envio à Evolution";
    assertEquals(message,row.path("erroMensagem").asText());
    assertTrue(row.has("erroBody")); assertEquals(failure,row.path("erroBody"),"Preserva inclusive null/false/zero para inspeção");
    assertFalse(row.has("response")); assertFalse(row.has("erroStatus"));
    assertEquals(7,row.path("mensagem_origem_id").asInt()); assertEquals("qa-throw",row.path("message_id_atual").asText());
    assertEquals("550000000001",row.path("numero").asText()); assertEquals("Resposta QA",row.path("textoResposta").asText());
    assertEquals(out.path("calls").get(0).path("body"),row.path("bodyEnviado"));
  }

  @ParameterizedTest(name="corpo de erro falsy: {0}")
  @ValueSource(strings={"null","false","0","\"\""})
  void corpoDeErroPreservaValorLiteralEStatusEmUmaTentativa(String bodyJson) throws Exception {
    JsonNode body=JSON.readTree(bodyJson);
    var failure=JSON.createObjectNode().put("message","Falha com corpo QA").put("error","Fallback QA").put("cause","Causa QA");
    failure.putObject("response").put("statusCode",503).set("body",body);
    var data=Map.of("numero","550000000001","textoResposta","Resposta QA","mensagem_origem_id",7,"message_id_atual","qa-body");
    JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("throwValue",failure));
    assertFalse(out.has("error")); assertRequest(out); assertEquals(1,out.path("result").size());
    JsonNode row=out.path("result").get(0).path("json");
    assertTrue(row.path("enviado").isBoolean()); assertFalse(row.path("enviado").asBoolean());
    assertEquals("indeterminado",row.path("resultadoEnvio").asText());
    assertEquals("Falha com corpo QA",row.path("erroMensagem").asText()); assertEquals(503,row.path("erroStatus").asInt());
    assertTrue(row.has("erroBody")); assertEquals(body,row.path("erroBody")); assertFalse(row.has("response"));
    assertEquals(7,row.path("mensagem_origem_id").asInt()); assertEquals("qa-body",row.path("message_id_atual").asText());
    assertEquals("550000000001",row.path("numero").asText()); assertEquals("Resposta QA",row.path("textoResposta").asText());
    assertEquals(out.path("calls").get(0).path("body"),row.path("bodyEnviado"));
  }


  @ParameterizedTest(name="NUL no identificador do recibo: posição {0}")
  @ValueSource(ints={0,1,2})
  void idDoReciboComNulMantemResultadoIndeterminadoSemReenvio(int position) throws Exception {
    String id=switch(position) {
      case 0 -> (char)0+"qa-receipt";
      case 1 -> "qa"+(char)0+"receipt";
      default -> "qa-receipt"+(char)0;
    };
    var response=Map.of("key",Map.of("id",id,"fromMe",true,"remoteJid","550000000001@s.whatsapp.net"),"status","PENDING");
    var data=Map.of("numero","550000000001","textoResposta","  Resposta QA  ","mensagem_origem_id",7,"message_id_atual","qa-nul-receipt");
    JsonNode original=JSON.valueToTree(response);
    JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("response",response));
    assertFalse(out.has("error")); assertRequest(out); assertEquals(1,out.path("result").size());
    JsonNode row=out.path("result").get(0).path("json");
    assertTrue(row.path("enviado").isBoolean()); assertFalse(row.path("enviado").asBoolean());
    assertEquals("indeterminado",row.path("resultadoEnvio").asText());
    assertEquals("Resposta da Evolution sem confirmação válida de envio",row.path("erroMensagem").asText());
    assertEquals(original,row.path("erroBody"),"Não remove NUL para transformar a identidade recebida");
    assertEquals(original,JSON.valueToTree(response)); assertFalse(row.has("response"));
    assertEquals("550000000001",row.path("numero").asText()); assertEquals(7,row.path("mensagem_origem_id").asInt());
    assertEquals("qa-nul-receipt",row.path("message_id_atual").asText()); assertEquals("Resposta QA",row.path("textoResposta").asText());
    assertEquals(out.path("calls").get(0).path("body"),row.path("bodyEnviado"));
  }

  @Test void idSemNulPreservaCaracteresLiteraisSemSanitizarRecibo() throws Exception {
    for(String id:new String[]{"qa'id-Á😊","qa-id\n\tfim"," qa-id-com-espacos "}) {
      var response=Map.of("key",Map.of("id",id,"fromMe",true,"remoteJid","550000000001@s.whatsapp.net"),"status","PENDING");
      JsonNode out=run(Map.of("numero","550000000001","textoResposta","Resposta QA"),Map.of("response",response));
      assertFalse(out.has("error")); assertRequest(out); assertEquals(1,out.path("result").size());
      JsonNode row=out.path("result").get(0).path("json");
      assertTrue(row.path("enviado").isBoolean()); assertTrue(row.path("enviado").asBoolean());
      assertEquals(JSON.valueToTree(response),row.path("response")); assertEquals(id,row.path("response").path("key").path("id").asText());
      assertFalse(row.has("erroBody")); assertEquals("550000000001",row.path("numero").asText());
    }
  }


  @ParameterizedTest(name="UTF-16 incompleto no ID do recibo: unidade {0}")
  @ValueSource(ints={0xD800,0xDBFF,0xDC00,0xDFFF})
  void idDoReciboUnicodeIncompletoNaoConfirmaOuReparaIdentidade(int unit) throws Exception {
    String surrogate=String.valueOf((char)unit);
    for(String id:new String[]{surrogate+"qa-receipt","qa"+surrogate+"receipt","qa-receipt"+surrogate}) {
      var response=Map.of("key",Map.of("id",id,"fromMe",true,"remoteJid","550000000001@s.whatsapp.net"),"status","PENDING");
      var data=Map.of("numero","550000000001","textoResposta","  Resposta QA  ","mensagem_origem_id",7,"message_id_atual","qa-unicode-receipt");
      JsonNode original=JSON.valueToTree(response);
      JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("response",response));
      assertFalse(out.has("error")); assertRequest(out); assertEquals(1,out.path("result").size());
      JsonNode row=out.path("result").get(0).path("json");
      assertTrue(row.path("enviado").isBoolean()); assertFalse(row.path("enviado").asBoolean());
      assertEquals("indeterminado",row.path("resultadoEnvio").asText());
      assertEquals("Resposta da Evolution sem confirmação válida de envio",row.path("erroMensagem").asText());
      assertEquals(original,row.path("erroBody"),"Não repara nem perde o recibo bruto para inspeção");
      assertEquals(id,row.path("erroBody").path("key").path("id").asText());
      assertFalse(row.has("response"),"ID incompleto não entra como resposta confirmada");
      assertEquals("550000000001",row.path("numero").asText()); assertEquals(7,row.path("mensagem_origem_id").asInt());
      assertEquals("qa-unicode-receipt",row.path("message_id_atual").asText()); assertEquals("Resposta QA",row.path("textoResposta").asText());
      assertEquals(out.path("calls").get(0).path("body"),row.path("bodyEnviado"));
    }
  }

  @Test void idDoReciboComParesUnicodeCompletosPreservaIdentidadeLiteral() throws Exception {
    for(int point:new int[]{0x10000,0x1F60A,0x10FFFF}) {
      String unicode=new String(Character.toChars(point));
      String id=" qa'Á-"+unicode+"-"+unicode+"\n\tfim ";
      var response=Map.of("key",Map.of("id",id,"fromMe",true,"remoteJid","550000000001@s.whatsapp.net"),"status","PENDING");
      var data=Map.of("numero","550000000001","textoResposta","Resposta QA","mensagem_origem_id",7,"message_id_atual","qa-valid-unicode");
      JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("response",response));
      assertFalse(out.has("error")); assertRequest(out); assertEquals(1,out.path("result").size());
      JsonNode row=out.path("result").get(0).path("json");
      assertTrue(row.path("enviado").isBoolean()); assertTrue(row.path("enviado").asBoolean());
      assertEquals(JSON.valueToTree(response),row.path("response")); assertEquals(id,row.path("response").path("key").path("id").asText());
      assertFalse(row.has("erroBody")); assertEquals(7,row.path("mensagem_origem_id").asInt());
      assertEquals("qa-valid-unicode",row.path("message_id_atual").asText());
      assertEquals("550000000001",row.path("numero").asText()); assertEquals("Resposta QA",row.path("textoResposta").asText());
      assertEquals(out.path("calls").get(0).path("body"),row.path("bodyEnviado"));
    }
  }

  private static void assertRequest(JsonNode out) {
    assertEquals(1, out.path("calls").size(), "Uma tentativa; o stub não faz rede");
    JsonNode call = out.path("calls").get(0);
    assertEquals("POST", call.path("method").asText());
    assertEquals("http://evolution:8080/message/sendText/qa-isolated", call.path("url").asText());
    assertEquals("qa-fake-key", call.path("headers").path("apikey").asText());
    assertEquals("550000000001", call.path("body").path("number").asText());
    assertTrue(call.path("json").asBoolean());
  }

  private static JsonNode run(Map<String,String> input, Map<String,?> http) throws Exception {
    return runEnvelope(Map.of("autorizado",true,"dados_envio",input),http);
  }

  @ParameterizedTest(name="autorização inválida: {0}")
  @ValueSource(strings={"false","string","missingPayload","array","flat"})
  void ausenciaDeAutorizacaoEstritaNaoTentaHttp(String scenario) throws Exception {
    var data=Map.of("numero","550000000001","textoResposta","Resposta QA");
    Map<String,?> input=switch(scenario) {
      case "false" -> Map.of("autorizado",false,"dados_envio",data);
      case "string" -> Map.of("autorizado","true","dados_envio",data);
      case "missingPayload" -> Map.of("autorizado",true);
      case "array" -> Map.of("autorizado",true,"dados_envio",java.util.List.of(data));
      default -> data;
    };
    JsonNode out=runEnvelope(input,Map.of());
    assertFalse(out.has("error")); assertEquals(0,out.path("result").size()); assertEquals(0,out.path("calls").size());
  }

  private static JsonNode runEnvelope(Map<String,?> input, Map<String,?> http) throws Exception {
    Process process = new ProcessBuilder("node", "support/send-message.cjs").redirectErrorStream(true).start();
    try {
      try (var stdin = process.getOutputStream()) { stdin.write(JSON.writeValueAsBytes(Map.of("code", code, "input", input, "http", http))); }
      assertTrue(process.waitFor(10, TimeUnit.SECONDS), "Timeout no remetente isolado");
      String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      assertEquals(0, process.exitValue(), output);
      return JSON.readTree(output);
    } finally { if (process.isAlive()) process.destroyForcibly(); }
  }
  @ParameterizedTest(name="resposta final sem conteúdo após limpeza: {0}")
  @ValueSource(strings={"literal","asteriscos","italicoLinhaUnica","controles"})
  void respostaFinalSoDeFormatacaoNaoTentaHttpNemProduzRecibo(String style) throws Exception {
    for(String raw:new String[]{"\u200B","\u200C","\u200D","\u200E\u200F","\u202E","\u2066\u2069","\u00AD","\u2060",
      (" \t\n\u200B"+(char)1+" ").repeat(100)}) {
      String text=switch(style) {
        case "asteriscos" -> "**"+raw+"**";
        case "italicoLinhaUnica" -> "_"+raw.replace("\n"," ").replace("\r"," ")+"_";
        case "controles" -> (char)1+" \n"+raw+" "+(char)7;
        default -> raw;
      };
      var data=Map.of("numero","550000000001","textoResposta",text,"mensagem_origem_id",7,"message_id_atual","qa-empty-final");
      JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("response",Map.of("key",Map.of("id","qa-unused"))));
      assertEquals("Texto da resposta vazio",out.path("error").path("message").asText());
      assertEquals(0,out.path("calls").size(),"Recusa antes de chamar o HTTP fictício; sem retry");
      assertFalse(out.has("result"),"Sem item confirmado ou indeterminado quando nenhuma chamada foi tentada");
    }
  }

  @Test void respostaFinalComTextoEmojiELinkMantemFormatacaoMetadadosEReciboCompleto() throws Exception {
    for(String text:new String[]{"👩‍💻","A\u200CB","\u2066Texto QA\u2069","Olá D'Ávila QA\nLinha\t😊",
      "https://www.suaempresa.com.br/qa_a_b?x=1&y=2"}) {
      for(String incoming:new String[]{text,"**"+text+"**"}) {
        var data=Map.of("numero","550000000001","textoResposta",incoming,"mensagem_atual","Entrada QA",
          "remote_jid_atual","550000000001@s.whatsapp.net","cliente",Map.of("nome","Pessoa\u200B QA"),
          "message_id_atual","qa-visible-final","mensagem_origem_id",7,"metadataQA",Map.of("origem","fixture isolada"));
        var response=Map.of("key",Map.of("id","qa-sent","fromMe",true,"remoteJid","550000000001@s.whatsapp.net"),"status","PENDING");
        JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("response",response));
        assertFalse(out.has("error"));assertRequest(out);assertEquals(1,out.path("result").size());
        com.fasterxml.jackson.databind.node.ObjectNode expected=JSON.valueToTree(data);
        expected.put("numero","550000000001").put("remoteJid","550000000001@s.whatsapp.net").put("mensagem","Entrada QA")
          .put("pushName","Pessoa\u200B QA").put("textoResposta",text).put("enviado",true);
        expected.set("bodyEnviado",JSON.valueToTree(Map.of("number","550000000001","text",text)));
        expected.set("response",JSON.valueToTree(response));
        assertEquals(expected,out.path("result").get(0).path("json"),"Formatação com conteúdo não é removida pela guarda");
        assertEquals(text,out.path("calls").get(0).path("body").path("text").asText());
      }
    }
  }

  @Test void guardaFinalNaoTrataPontuacaoLiteralComoMensagemVazia() throws Exception {
    // A limpeza existente não elimina itálico atravessando linhas. Os underscores continuam conteúdo literal.
    String text="_\n\u200B\n_";
    JsonNode out=run(Map.of("numero","550000000001","textoResposta",text),Map.of("response",Map.of("key",Map.of("id","qa-punctuation"))));
    assertFalse(out.has("error"));assertRequest(out);assertEquals(1,out.path("result").size());
    assertTrue(out.path("result").get(0).path("json").path("enviado").asBoolean());
    assertEquals(text,out.path("calls").get(0).path("body").path("text").asText());
  }

  @ParameterizedTest(name="texto final UTF-16 incompleto: {0}")
  @ValueSource(strings={"literal","markdown","link","misto"})
  void textoFinalUtf16IncompletoRecusaAntesDoHttpSemItemOuRetry(String style) throws Exception {
    for(char unit:new char[]{(char)0xD800,(char)0xDBFF,(char)0xDC00,(char)0xDFFF}) {
      for(String raw:new String[]{unit+"QA","QA"+unit+"fim","QA"+unit}) {
        String text=switch(style) {
          case "markdown" -> "**"+raw+"**";
          case "link" -> "https://www.suaempresa.com.br/"+raw;
          case "misto" -> "👩‍💻 "+raw+" 😊";
          default -> raw;
        };
        var data=Map.of("numero","550000000001","textoResposta",text,"mensagem_origem_id",7,
          "message_id_atual","qa-malformed-final","metadataQA",Map.of("origem","fixture isolada"));
        var response=Map.of("key",Map.of("id","qa-unused","fromMe",true,"remoteJid","550000000001@s.whatsapp.net"),"status","PENDING");
        JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("response",response));
        assertEquals("Texto da resposta contém UTF-16 incompleto",out.path("error").path("message").asText());
        assertEquals(0,out.path("calls").size(),"Texto malformado não é reparado/enviado; sem retry");
        assertFalse(out.has("result"),"Sem item confirmado ou indeterminado quando nenhuma chamada foi tentada");
      }
    }
  }

  @Test void textoFinalUnicodeCompletoPreservaExtremosEmojiReplacementLiteralEMetadados() throws Exception {
    for(int point:new int[]{0x10000,0x1F60A,0x10FFFF,0xFFFD}) {
      String unicode=new String(Character.toChars(point));
      String text="Olá D'Ávila QA "+unicode+" 👩‍💻\nLinha\tA\u200CB";
      for(String incoming:new String[]{text,"**"+text+"**"}) {
        var data=Map.of("numero","550000000001","textoResposta",incoming,"mensagem_atual","Entrada QA",
          "remote_jid_atual","550000000001@s.whatsapp.net","cliente",Map.of("nome","Pessoa QA"),
          "message_id_atual","qa-unicode-final","mensagem_origem_id",7,"metadataQA",Map.of("origem","fixture isolada"));
        var response=Map.of("key",Map.of("id","qa-sent","fromMe",true,"remoteJid","550000000001@s.whatsapp.net"),"status","PENDING");
        JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("response",response));
        assertFalse(out.has("error"));assertRequest(out);assertEquals(1,out.path("result").size());
        com.fasterxml.jackson.databind.node.ObjectNode expected=JSON.valueToTree(data);
        expected.put("numero","550000000001").put("remoteJid","550000000001@s.whatsapp.net").put("mensagem","Entrada QA")
          .put("pushName","Pessoa QA").put("textoResposta",text).put("enviado",true);
        expected.set("bodyEnviado",JSON.valueToTree(Map.of("number","550000000001","text",text)));
        expected.set("response",JSON.valueToTree(response));
        assertEquals(expected,out.path("result").get(0).path("json"),"Mantém conteúdo Unicode válido e metadados literais");
        assertEquals(text,out.path("calls").get(0).path("body").path("text").asText());
      }
    }
  }

  private static com.fasterxml.jackson.databind.node.ObjectNode payloadComResultadoAnterior(String scenario) {
    var data=JSON.createObjectNode().put("numero","550000000001").put("textoResposta","  Resposta QA  ")
      .put("mensagem_origem_id",7).put("message_id_atual","qa-atual").put("mensagem","Entrada QA")
      .put("remoteJid","550000000001@s.whatsapp.net").put("pushName","Pessoa QA");
    data.set("metadataQA",JSON.valueToTree(Map.of("enviado","metadado literal","response",Map.of("preservar",true))));
    data.put("enviado",scenario.equals("confirmado")).put("resultadoEnvio","indeterminado")
      .put("erroMensagem","Erro anterior QA").put("erroStatus",500);
    data.set("response",JSON.valueToTree(Map.of("key",Map.of("id","qa-recibo-antigo"))));
    data.set("bodyEnviado",JSON.valueToTree(Map.of("number","550000000099","text","Texto anterior QA")));
    data.set("erroBody",JSON.valueToTree(Map.of("anterior",true)));
    if(scenario.equals("tipos_incompativeis")) {
      data.set("enviado",JSON.createArrayNode().add("antigo"));data.putNull("response");data.put("resultadoEnvio",42);
      data.set("erroMensagem",JSON.createObjectNode().put("antigo",true));data.put("erroStatus",false);
      data.put("erroBody","anterior literal");data.putNull("bodyEnviado");
    }
    return data;
  }

  private static com.fasterxml.jackson.databind.node.ObjectNode resultadoSemDiagnosticoAnterior(JsonNode data) {
    com.fasterxml.jackson.databind.node.ObjectNode expected=data.deepCopy();
    expected.remove(java.util.List.of("enviado","resultadoEnvio","response","bodyEnviado","erroMensagem","erroStatus","erroBody"));
    expected.put("textoResposta","Resposta QA");
    expected.set("bodyEnviado",JSON.valueToTree(Map.of("number","550000000001","text","Resposta QA")));
    return expected;
  }

  @ParameterizedTest(name="recibo atual sem erro herdado: {0}")
  @ValueSource(strings={"confirmado","indeterminado","tipos_incompativeis"})
  void sucessoAtualNaoHerdaDiagnosticoOuCorpoDeOutraTentativa(String scenario) throws Exception {
    var data=payloadComResultadoAnterior(scenario);
    var response=Map.of("key",Map.of("id","qa-recibo-atual","fromMe",true,"remoteJid","550000000001@s.whatsapp.net"),"status","PENDING");
    JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("response",response));
    assertFalse(out.has("error"));assertRequest(out);assertEquals(1,out.path("result").size());
    var expected=resultadoSemDiagnosticoAnterior(data);
    expected.put("enviado",true);expected.set("response",JSON.valueToTree(response));
    assertEquals(expected,out.path("result").get(0).path("json"),"Só recibo atual, correlação e metadados de domínio");
    assertFalse(out.path("result").get(0).path("json").has("resultadoEnvio"));
    assertFalse(out.path("result").get(0).path("json").has("erroMensagem"));
  }

  @ParameterizedTest(name="recibo atual incompatível sem recibo herdado: {0}")
  @ValueSource(strings={"confirmado","indeterminado","tipos_incompativeis"})
  void reciboIncompativelNaoHerdaConfirmacaoOuStatusDeOutraTentativa(String scenario) throws Exception {
    var data=payloadComResultadoAnterior(scenario);
    var response=Map.of("key",Map.of("id","qa-recibo-atual"),"status","UNKNOWN");
    JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("response",response));
    assertFalse(out.has("error"));assertRequest(out);assertEquals(1,out.path("result").size());
    var expected=resultadoSemDiagnosticoAnterior(data);
    expected.put("enviado",false).put("resultadoEnvio","indeterminado")
      .put("erroMensagem","Resposta da Evolution sem confirmação válida de envio");
    expected.set("erroBody",JSON.valueToTree(response));
    assertEquals(expected,out.path("result").get(0).path("json"),"Preserva só diagnóstico da resposta atual, sem retry");
    assertFalse(out.path("result").get(0).path("json").has("response"));
    assertFalse(out.path("result").get(0).path("json").has("erroStatus"));
  }

  @ParameterizedTest(name="rejeição atual sem recibo herdado: {0}")
  @ValueSource(strings={"confirmado","indeterminado","tipos_incompativeis"})
  void rejeicaoAtualNaoHerdaReciboEDiagnosticoDeOutraTentativa(String scenario) throws Exception {
    var data=payloadComResultadoAnterior(scenario);
    var failure=Map.of("message","Erro atual QA","statusCode",503,"error",Map.of("atual",true));
    JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("throwValue",failure));
    assertFalse(out.has("error"));assertRequest(out);assertEquals(1,out.path("result").size());
    var expected=resultadoSemDiagnosticoAnterior(data);
    expected.put("enviado",false).put("resultadoEnvio","indeterminado").put("erroMensagem","Erro atual QA").put("erroStatus",503);
    expected.set("erroBody",JSON.valueToTree(Map.of("atual",true)));
    assertEquals(expected,out.path("result").get(0).path("json"),"Sem recibo de outra tentativa ou perda de correlação");
    assertFalse(out.path("result").get(0).path("json").has("response"));
  }



  private static com.fasterxml.jackson.databind.node.ObjectNode destinatarioPayload(String field, JsonNode recipient) {
    var data=JSON.createObjectNode().put("textoResposta","  Resposta QA  ")
      .put("mensagem_origem_id",7).put("message_id_atual","qa-destinatario");
    data.set("metadataQA",JSON.valueToTree(Map.of("origem","fixture isolada")));
    if(field.equals("cliente.telefone")) {
      var client=JSON.createObjectNode().put("nome","Pessoa QA");client.set("telefone",recipient);data.set("cliente",client);
    } else data.set(field,recipient);
    return data;
  }

  @ParameterizedTest(name="destinatário inválido no campo: {0}")
  @ValueSource(strings={"numero","telefone","cliente.telefone","remoteJid","remote_jid_atual"})
  void destinatarioInvalidoNaoViraOutroNumeroNemTentaHttp(String field) throws Exception {
    JsonNode invalid=JSON.readTree("""
      ["550000000001@lid","550000000001@g.us","550000000001@broadcast","550000000001@example.test",
       "x550000000001","550000000001 ext 42","550000000001:7@s.whatsapp.net","+550000000001@s.whatsapp.net",
       "5.5e11","550000000001/2","123456789012345678901","123456789012345678901@s.whatsapp.net",
       550000000001,["550000000001"],{"telefone":"550000000001"},true]
      """);
    for(JsonNode recipient:invalid) {
      var data=destinatarioPayload(field,recipient);
      if(field.equals("numero")) data.put("telefone","550000000099"); // Não substituir identidade primária inválida pelo fallback.
      var response=Map.of("key",Map.of("id","qa-nao-deve-ser-usado"));
      JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("response",response));
      assertEquals("Destinatário inválido para envio",out.path("error").path("message").asText(),field+" "+recipient);
      assertEquals(0,out.path("calls").size(),"Recusa antes do HTTP fictício; sem retry ou destinatário alternativo");
      assertFalse(out.has("result"),"Sem recibo ou resultado indeterminado se nenhuma tentativa ocorreu");
    }
  }

  @Test void telefonesFormatadosJidCanonicoELimitesTextuaisPreservamSaidaEMetadadosNosCincoCampos() throws Exception {
    for(String field:new String[]{"numero","telefone","cliente.telefone","remoteJid","remote_jid_atual"}) {
      for(String raw:new String[]{"550000000001","+55 (00) 0000-0001"," 550000000001@s.whatsapp.net ",
        "55.000.000.0001","1","12345678901234567890"}) {
        String number=raw.replace("@s.whatsapp.net","").replaceAll("\\D","");
        var data=destinatarioPayload(field,JSON.valueToTree(raw));
        var response=Map.of("key",Map.of("id","qa-recibo","fromMe",true,"remoteJid",number+"@s.whatsapp.net"),"status","PENDING");
        JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("response",response));
        assertFalse(out.has("error"));assertEquals(1,out.path("calls").size());assertEquals(1,out.path("result").size());
        var body=Map.of("number",number,"text","Resposta QA");
        assertEquals(JSON.valueToTree(Map.of("method","POST","url","http://evolution:8080/message/sendText/qa-isolated",
          "headers",Map.of("apikey","qa-fake-key","Content-Type","application/json"),"body",body,"json",true)),out.path("calls").get(0));
        com.fasterxml.jackson.databind.node.ObjectNode expected=data.deepCopy();
        expected.put("numero",number).put("textoResposta","Resposta QA").put("enviado",true).put("mensagem","")
          .put("remoteJid",data.has("remoteJid")?raw:data.has("remote_jid_atual")?raw:"")
          .put("pushName",field.equals("cliente.telefone")?"Pessoa QA":"");
        expected.set("bodyEnviado",JSON.valueToTree(body));expected.set("response",JSON.valueToTree(response));
        assertEquals(expected,out.path("result").get(0).path("json"),"Sem alteração dos metadados ou regras de recibo");
      }
    }
  }

  @ParameterizedTest(name="recibo sem identidade visivel: {index}")
  @ValueSource(strings={"\u200B\u2060","\u034F","\uFE0F","\u3164","\u001F"," \t\u200B\uFE0F\n"})
  void reciboApenasInvisivelFicaIndeterminadoSemRetry(String id) throws Exception {
    var data=JSON.createObjectNode().put("numero","550000000001").put("textoResposta","Resposta QA")
      .put("message_id_atual","qa-origem").put("mensagem_origem_id",7);
    data.set("extraQA",JSON.valueToTree(Map.of("origem","fixture","ids",java.util.List.of(2,3))));
    var response=Map.of("key",Map.of("id",id,"fromMe",true,"remoteJid","550000000001@s.whatsapp.net"),"status","PENDING");
    JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("response",response));
    assertFalse(out.has("error"));assertEquals(1,out.path("calls").size(),"Uma tentativa ficticia, nenhum retry");
    assertEquals(1,out.path("result").size());
    var body=Map.of("number","550000000001","text","Resposta QA");
    assertEquals(JSON.valueToTree(Map.of("method","POST","url","http://evolution:8080/message/sendText/qa-isolated",
      "headers",Map.of("apikey","qa-fake-key","Content-Type","application/json"),"body",body,"json",true)),out.path("calls").get(0));
    var expected=data.deepCopy();
    expected.put("enviado",false).put("resultadoEnvio","indeterminado")
      .put("erroMensagem","Resposta da Evolution sem confirmação válida de envio");
    expected.set("bodyEnviado",JSON.valueToTree(body));expected.set("erroBody",JSON.valueToTree(response));
    assertEquals(expected,out.path("result").get(0).path("json"),"Recibo bruto e correlacao preservados sem confirmar envio");
    assertFalse(out.path("result").get(0).path("json").has("response"));
  }

  @Test void reciboComConteudoMantemIdLiteralInclusiveUnicodeIgnoravel() throws Exception {
    for(String id:new String[]{"qa\u200B-id"," \u034FQA\uFE0F ","qa-👩‍💻","?"}) {
      var data=JSON.createObjectNode().put("numero","550000000001").put("textoResposta","Resposta QA")
        .put("message_id_atual","qa-origem").put("mensagem_origem_id",7).put("extraQA","literal");
      var response=Map.of("key",Map.of("id",id,"fromMe",true,"remoteJid","550000000001@s.whatsapp.net"),"status","PENDING");
      JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("response",response));
      assertFalse(out.has("error"));assertEquals(1,out.path("calls").size());assertEquals(1,out.path("result").size());
      var expected=data.deepCopy();
      expected.put("enviado",true).put("remoteJid","").put("mensagem","").put("pushName","");
      expected.set("bodyEnviado",JSON.valueToTree(Map.of("number","550000000001","text","Resposta QA")));
      expected.set("response",JSON.valueToTree(response));
      assertEquals(expected,out.path("result").get(0).path("json"),"Nao limpa nem repara identificadores com conteudo");
    }
  }

  @ParameterizedTest(name="texto final apenas ignoravel: {index}")
  @ValueSource(strings={"\u034F","\uFE0F","\u3164"," \t\u200B\uFE0F\n","**\u034F**","_\u3164_"})
  void textoFinalApenasIgnoravelRecusaSemTentarHttp(String text) throws Exception {
    var data=Map.of("numero","550000000001","textoResposta",text,"message_id_atual","qa-invisivel");
    JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),
      Map.of("response",Map.of("key",Map.of("id","qa-nao-usado"))));
    assertEquals("Texto da resposta vazio",out.path("error").path("message").asText());
    assertEquals(0,out.path("calls").size(),"Nenhuma tentativa ou retry");
    assertFalse(out.has("result"));
  }

  @Test void textoFinalComConteudoPreservaIgnoraveisLiterais() throws Exception {
    for(String text:new String[]{"QA\u034F","\u3164QA\uFE0F","👩‍💻\uFE0F","https://www.suaempresa.com.br/QA\u034F"}) {
      var data=Map.of("numero","550000000001","textoResposta",text,"message_id_atual","qa-conteudo");
      var response=Map.of("key",Map.of("id","qa-confirmado"));
      JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("response",response));
      assertFalse(out.has("error"));assertEquals(1,out.path("calls").size());
      assertEquals(text,out.path("calls").get(0).path("body").path("text").asText());
      com.fasterxml.jackson.databind.node.ObjectNode expected=JSON.valueToTree(data);
      expected.put("enviado",true).put("remoteJid","").put("mensagem","").put("pushName","");
      expected.set("bodyEnviado",JSON.valueToTree(Map.of("number","550000000001","text",text)));
      expected.set("response",JSON.valueToTree(response));
      assertEquals(expected,out.path("result").get(0).path("json"));
    }
  }

  @ParameterizedTest(name="destinatario com quebra de linha: {index}")
  @ValueSource(strings={"\n","\r","\u2028","\u2029"})
  void destinatarioMultilinhaNaoJuntaDigitosNemTentaHttp(String separator) throws Exception {
    for(String field:new String[]{"numero","telefone","cliente.telefone","remoteJid","remote_jid_atual"}) {
      for(String raw:new String[]{"550000"+separator+"000001",separator+"550000000001@s.whatsapp.net","550000000001"+separator}) {
        var data=destinatarioPayload(field,JSON.valueToTree(raw));
        if(field.equals("numero"))data.put("telefone","550000000099");
        JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),
          Map.of("response",Map.of("key",Map.of("id","qa-nao-usado"))));
        assertEquals("Destinatário inválido para envio",out.path("error").path("message").asText());
        assertEquals(0,out.path("calls").size(),"Sem normalizar multiline, fallback ou retry");
        assertFalse(out.has("result"));
      }
    }
  }

  @ParameterizedTest(name="destinatario falsy invalido: {0}")
  @ValueSource(strings={"false","0"})
  void destinatarioInvalidoFalsyNaoSelecionaOutroTelefone(String raw) throws Exception {
    for(String field:new String[]{"numero","telefone","cliente.telefone","remoteJid","remote_jid_atual"}) {
      var data=destinatarioPayload(field,JSON.readTree(raw));
      if(!field.equals("remote_jid_atual"))data.put("remote_jid_atual","550000000099@s.whatsapp.net");
      JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),
        Map.of("response",Map.of("key",Map.of("id","qa-nao-usado"))));
      assertEquals("Destinatário inválido para envio",out.path("error").path("message").asText());
      assertEquals(0,out.path("calls").size());assertFalse(out.has("result"));
    }
  }

  @Test void destinatarioAusenteNuloOuVazioMantemFallbackTextual() throws Exception {
    for(String raw:new String[]{"null","\"\"","ausente"}) {
      var data=JSON.createObjectNode().put("telefone","550000000001").put("textoResposta","Resposta QA").put("message_id_atual","qa-fallback");
      if(!raw.equals("ausente"))data.set("numero",JSON.readTree(raw));
      var response=Map.of("key",Map.of("id","qa-confirmado"));
      JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("response",response));
      assertFalse(out.has("error"));assertEquals(1,out.path("calls").size());
      com.fasterxml.jackson.databind.node.ObjectNode expected=data.deepCopy();
      expected.put("numero","550000000001").put("remoteJid","").put("mensagem","").put("pushName","").put("enviado",true);
      expected.set("bodyEnviado",JSON.valueToTree(Map.of("number","550000000001","text","Resposta QA")));
      expected.set("response",JSON.valueToTree(response));
      assertEquals(expected,out.path("result").get(0).path("json"));
    }
  }

  @ParameterizedTest(name="status de erro explicito preservado: {0}")
  @ValueSource(strings={"0","false","\"\"","null"})
  void statusDeErroExplicitoNaoSomeNemUsaFallbackPorSerFalsy(String statusJson) throws Exception {
    JsonNode status=JSON.readTree(statusJson);
    for(boolean nested:new boolean[]{false,true}) {
      var failure=JSON.createObjectNode().put("message","Falha status QA").put("error","Corpo primario QA");
      failure.set("statusCode",status);
      if(nested)failure.putObject("response").put("statusCode",503).put("body","Corpo resposta QA");
      var data=JSON.createObjectNode().put("numero","550000000001").put("textoResposta","Resposta QA")
        .put("message_id_atual","qa-status-literal").put("mensagem_origem_id",7).put("metadataQA","preservado");
      JsonNode original=data.deepCopy();
      JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("throwValue",failure));
      assertFalse(out.has("error"));assertRequest(out);assertEquals(1,out.path("result").size());
      var expected=data.deepCopy();
      expected.put("enviado",false).put("resultadoEnvio","indeterminado").put("erroMensagem","Falha status QA");
      expected.set("erroStatus",status);
      expected.put("erroBody",nested?"Corpo resposta QA":"Corpo primario QA");
      expected.set("bodyEnviado",JSON.valueToTree(Map.of("number","550000000001","text","Resposta QA")));
      assertEquals(expected,out.path("result").get(0).path("json"),"Diagnostico literal sem inferir outro status ou confirmar envio");
      assertEquals(original,data);
    }
  }

  @Test void statusAusenteUsaDiagnosticoDaRespostaSemRepetirTentativa() throws Exception {
    for(String raw:new String[]{"0","false","\"\"","null","503"}) {
      JsonNode status=JSON.readTree(raw);
      var failure=JSON.createObjectNode().put("message","Falha status QA");
      var response=failure.putObject("response").put("body","Corpo resposta QA");
      response.set("statusCode",status);
      var data=JSON.createObjectNode().put("numero","550000000001").put("textoResposta","Resposta QA")
        .put("message_id_atual","qa-status-fallback").put("mensagem_origem_id",7);
      JsonNode out=runEnvelope(Map.of("autorizado",true,"dados_envio",data),Map.of("throwValue",failure));
      assertFalse(out.has("error"));assertRequest(out);assertEquals(1,out.path("result").size());
      var expected=data.deepCopy();
      expected.put("enviado",false).put("resultadoEnvio","indeterminado").put("erroMensagem","Falha status QA")
        .put("erroBody","Corpo resposta QA");
      expected.set("erroStatus",status);
      expected.set("bodyEnviado",JSON.valueToTree(Map.of("number","550000000001","text","Resposta QA")));
      assertEquals(expected,out.path("result").get(0).path("json"));
    }
  }
}
