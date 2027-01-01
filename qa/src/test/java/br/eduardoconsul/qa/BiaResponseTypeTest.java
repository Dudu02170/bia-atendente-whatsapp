package br.eduardoconsul.qa;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.core.type.TypeReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class BiaResponseTypeTest {
  private static final ObjectMapper JSON=new ObjectMapper();
  private static final Map<String,String> code=new HashMap<>();
  private static final List<String> OUTPUT_NODES=List.of("Limpar resposta final","Validador final","Enviar mensagem");

  @BeforeAll static void load() throws Exception {
    for(JsonNode node:JSON.readTree(Path.of("../workflows/bia-atendimento.json").toFile()).path("nodes"))
      if(node.path("parameters").has("jsCode")) code.put(node.path("name").asText(),node.path("parameters").path("jsCode").asText());
    for(String name:OUTPUT_NODES) assertNotNull(code.get(name)); assertNotNull(code.get("Chamar IA"));
  }

  @ParameterizedTest(name="textoResposta não textual: {0}")
  @ValueSource(strings={"true","42","1.5","{}","[]","[\"QA\"]","{\"texto\":\"QA\"}","null","false","0"})
  void tiposInvalidosNaoSaoConvertidosNemEnviados(String json) throws Exception {
    Map<String,Object> data=base(); data.put("textoResposta",JSON.readTree(json));
    for(String name:OUTPUT_NODES) {
      JsonNode out=run(name,name.equals("Enviar mensagem")?Map.of("autorizado",true,"dados_envio",data):data,sendResponse());
      assertFalse(out.has("error"),name); assertEquals(0,out.path("result").size(),name);
      assertEquals(0,out.path("calls").size(),name+": nenhum HTTP para conteúdo inválido");
    }
  }

  @Test void ausenciaEStringVaziaMantemRecusaAnterior() throws Exception {
    for(boolean missing:List.of(true,false)) {
      Map<String,Object> data=base(); if(!missing) data.put("textoResposta","");
      for(String name:OUTPUT_NODES) {
        JsonNode out=run(name,name.equals("Enviar mensagem")?Map.of("autorizado",true,"dados_envio",data):data,sendResponse());
        assertFalse(out.has("error")); assertEquals(0,out.path("result").size()); assertEquals(0,out.path("calls").size());
      }
    }
  }

  @ParameterizedTest(name="texto de IA inválido: {0}")
  @ValueSource(strings={"true","{}","[]","42","null"})
  void iaRecusaTipoInvalidoComErroExplicitoSemEnvio(String json) throws Exception {
    var response=Map.of("content",List.of(Map.of("text",JSON.readTree(json))));
    JsonNode out=run("Chamar IA",base(),response);
    assertEquals("Resposta da IA sem texto válido",out.path("error").path("message").asText());
    assertFalse(out.has("result")); assertEquals(1,out.path("calls").size(),"Somente requisição IA simulada, sem WhatsApp");
    assertIaRequest(out);
  }

  @ParameterizedTest(name="string válida: {0}")
  @ValueSource(strings={"Resposta QA","  Resposta QA  ","**Resposta QA**","0"})
  void stringsValidasSeguemDaIaAteRemetentePreservandoMetadados(String text) throws Exception {
    JsonNode ai=run("Chamar IA",base(),Map.of("content",List.of(Map.of("text",text))));
    assertFalse(ai.has("error")); assertEquals(1,ai.path("result").size()); assertIaRequest(ai);
    String expected=text.replace("*","").trim();
    JsonNode row=ai.path("result").get(0).path("json"); assertEquals(expected,row.path("textoResposta").asText());
    for(String name:List.of("Limpar resposta final","Validador final")) {
      JsonNode out=run(name,JSON.convertValue(row,new TypeReference<Map<String,Object>>() {}),sendResponse());
      assertFalse(out.has("error")); assertEquals(0,out.path("calls").size()); assertEquals(1,out.path("result").size());
      row=out.path("result").get(0).path("json"); assertEquals(expected,row.path("textoResposta").asText());
    }
    assertEquals(7,row.path("mensagem_origem_id").asInt()); assertEquals("qa-types",row.path("message_id_atual").asText());
    assertEquals(JSON.valueToTree(List.of("metadado",2)),row.path("extraQA"));
    JsonNode sent=run("Enviar mensagem",Map.of("autorizado",true,"dados_envio",JSON.convertValue(row,new TypeReference<Map<String,Object>>() {})),sendResponse());
    assertFalse(sent.has("error")); assertEquals(1,sent.path("calls").size()); assertEquals(1,sent.path("result").size());
    assertEquals(expected,sent.path("calls").get(0).path("body").path("text").asText());
    assertEquals("550000000001",sent.path("calls").get(0).path("body").path("number").asText());
    assertTrue(sent.path("result").get(0).path("json").path("enviado").asBoolean());
  }


  @ParameterizedTest(name="Unicode incompleto na resposta IA: unidade {0}")
  @ValueSource(ints={0xD800,0xDBFF,0xDC00,0xDFFF})
  void iaRecusaUnicodeIncompletoAntesDeLimpezaCorteOuEnvio(int unit) throws Exception {
    String isolated=String.valueOf((char)unit);
    for(String text:new String[]{isolated+"Resposta QA","Antes"+isolated+"Depois","Resposta QA"+isolated,"Texto QA ".repeat(100)+isolated}) {
      for(boolean ongoing:List.of(false,true)) {
        Map<String,Object> input=base();
        input.put("conversaEmAndamento",ongoing);
        input.put("historico_recente",ongoing?List.of(Map.of("role","user","content","Histórico QA")):List.of());
        JsonNode out=run("Chamar IA",input,Map.of("content",List.of(Map.of("text",text))));
        assertEquals("Resposta da IA com Unicode incompleto",out.path("error").path("message").asText());
        assertFalse(out.has("result"),"Não produz resposta corrigida/fallback para seguir ao envio");
        assertIaRequest(out);
        assertEquals(1,out.path("calls").size(),"Uma requisição IA fictícia; nenhum retry ou envio Evolution");
      }
    }
  }

  @Test void unicodeCompletoDaIaPreservaTextoEMetadadosAteRemetenteSimulado() throws Exception {
    for(int point:new int[]{0x10000,0x1F60A,0x10FFFF}) {
      String unicode=new String(Character.toChars(point));
      String expected="Resposta QA Á ' "+unicode+" "+unicode;
      for(boolean ongoing:List.of(false,true)) {
        Map<String,Object> input=base();
        input.put("conversaEmAndamento",ongoing);
        input.put("historico_recente",ongoing?List.of(Map.of("role","user","content","Histórico QA")):List.of());
        JsonNode ai=run("Chamar IA",input,Map.of("content",List.of(Map.of("text",expected))));
        assertFalse(ai.has("error"));assertEquals(1,ai.path("result").size());assertIaRequest(ai);
        JsonNode row=ai.path("result").get(0).path("json");
        assertEquals(expected,row.path("textoResposta").asText());
        for(String name:List.of("Limpar resposta final","Validador final")) {
          JsonNode out=run(name,JSON.convertValue(row,new TypeReference<Map<String,Object>>() {}),sendResponse());
          assertFalse(out.has("error"));assertEquals(0,out.path("calls").size());assertEquals(1,out.path("result").size());
          row=out.path("result").get(0).path("json");assertEquals(expected,row.path("textoResposta").asText());
        }
        assertEquals(7,row.path("mensagem_origem_id").asInt());assertEquals("qa-types",row.path("message_id_atual").asText());
        assertEquals(JSON.valueToTree(List.of("metadado",2)),row.path("extraQA"));
        assertEquals(JSON.valueToTree(input.get("historico_recente")),row.path("historico_recente"));
        JsonNode sent=run("Enviar mensagem",Map.of("autorizado",true,"dados_envio",JSON.convertValue(row,new TypeReference<Map<String,Object>>() {})),sendResponse());
        assertFalse(sent.has("error"));assertEquals(1,sent.path("calls").size());assertEquals(1,sent.path("result").size());
        assertEquals(expected,sent.path("calls").get(0).path("body").path("text").asText());
        assertEquals("550000000001",sent.path("calls").get(0).path("body").path("number").asText());
        JsonNode delivered=sent.path("result").get(0).path("json");
        assertTrue(delivered.path("enviado").isBoolean());assertTrue(delivered.path("enviado").asBoolean());
        assertEquals(expected,delivered.path("textoResposta").asText());
        assertEquals(7,delivered.path("mensagem_origem_id").asInt());assertEquals("qa-types",delivered.path("message_id_atual").asText());
        assertEquals(JSON.valueToTree(List.of("metadado",2)),delivered.path("extraQA"));
      }
    }
  }


  @ParameterizedTest(name="IA preserva {0} blocos textuais em ordem")
  @ValueSource(ints={2,3})
  void blocosTextuaisPercorremSaidaCompletaSemPerderMetadados(int count) throws Exception {
    List<Map<String,String>> blocks=new ArrayList<>();
    for(int i=1;i<=count;i++) blocks.add(Map.of("type","text","text","Trecho "+i+" QA Á 😊."));
    String expected=String.join("\n\n",blocks.stream().map(b->b.get("text")).toList());
    for(boolean ongoing:List.of(false,true)) {
      Map<String,Object> input=base();input.put("conversaEmAndamento",ongoing);
      input.put("historico_recente",ongoing?List.of(Map.of("role","user","content","Histórico QA")):List.of());
      JsonNode ai=run("Chamar IA",input,Map.of("content",blocks));
      assertFalse(ai.has("error"));assertEquals(1,ai.path("result").size());assertIaRequest(ai);
      JsonNode row=ai.path("result").get(0).path("json");assertEquals(expected,row.path("textoResposta").asText());
      for(String name:List.of("Limpar resposta final","Validador final")) {
        JsonNode out=run(name,JSON.convertValue(row,new TypeReference<Map<String,Object>>() {}),sendResponse());
        assertFalse(out.has("error"));assertEquals(0,out.path("calls").size());assertEquals(1,out.path("result").size());
        row=out.path("result").get(0).path("json");assertEquals(expected,row.path("textoResposta").asText());
      }
      assertEquals(7,row.path("mensagem_origem_id").asInt());assertEquals("qa-types",row.path("message_id_atual").asText());
      assertEquals(JSON.valueToTree(input.get("extraQA")),row.path("extraQA"));
      assertEquals(JSON.valueToTree(input.get("historico_recente")),row.path("historico_recente"));
      JsonNode sent=run("Enviar mensagem",Map.of("autorizado",true,"dados_envio",JSON.convertValue(row,new TypeReference<Map<String,Object>>() {})),sendResponse());
      assertFalse(sent.has("error"));assertEquals(1,sent.path("calls").size());assertEquals(1,sent.path("result").size());
      assertEquals(expected,sent.path("calls").get(0).path("body").path("text").asText());
      assertEquals("550000000001",sent.path("calls").get(0).path("body").path("number").asText());
      JsonNode delivered=sent.path("result").get(0).path("json");assertTrue(delivered.path("enviado").asBoolean());
      assertEquals(expected,delivered.path("textoResposta").asText());assertEquals(7,delivered.path("mensagem_origem_id").asInt());
      assertEquals("qa-types",delivered.path("message_id_atual").asText());assertEquals(JSON.valueToTree(input.get("extraQA")),delivered.path("extraQA"));
    }
  }

  @ParameterizedTest(name="bloco incompatível não permite resposta parcial: {0}")
  @ValueSource(strings={"null","{\"text\":42}","{\"type\":\"tool_use\",\"text\":\"Texto QA\"}","{\"type\":\"thinking\",\"text\":\"Texto QA\"}"})
  void blocoIncompativelEmQualquerPosicaoRecusaRespostaInteira(String invalid) throws Exception {
    for(int position=0;position<3;position++) {
      var blocks=JSON.createArrayNode();
      for(int i=0;i<3;i++)blocks.add(i==position?JSON.readTree(invalid):JSON.valueToTree(Map.of("type","text","text","Trecho válido QA")));
      JsonNode out=run("Chamar IA",base(),Map.of("content",blocks));
      assertEquals("Resposta da IA sem texto válido",out.path("error").path("message").asText());
      assertFalse(out.has("result"));assertIaRequest(out);assertEquals(1,out.path("calls").size(),"Sem retry ou chamada Evolution");
    }
  }

  @Test void contentPrecisaSerArrayNaoVazioSemAceitarObjetoIndexado() throws Exception {
    for(String content:List.of("null","[]","{}","\"Texto QA\"","{\"0\":{\"text\":\"Texto QA\"}}")) {
      JsonNode out=run("Chamar IA",base(),Map.of("content",JSON.readTree(content)));
      assertEquals("Resposta da IA sem texto válido",out.path("error").path("message").asText());
      assertFalse(out.has("result"));assertIaRequest(out);
    }
  }

  @Test void blocosVaziosNaoFabricamRespostaOuFallback() throws Exception {
    JsonNode out=run("Chamar IA",base(),Map.of("content",List.of(Map.of("type","text","text"," \t"),Map.of("text","\n"))));
    assertTrue(out.path("error").path("message").asText().startsWith("Resposta vazia da IA:"));
    assertFalse(out.has("result"));assertIaRequest(out);
  }

  @Test void unicodeIncompletoEmBlocoPosteriorERecusadoAntesDoCorte() throws Exception {
    for(int unit:new int[]{0xD800,0xDBFF,0xDC00,0xDFFF}) {
      JsonNode out=run("Chamar IA",base(),Map.of("content",List.of(
        Map.of("type","text","text","Texto QA ".repeat(100)),
        Map.of("type","text","text","Depois"+String.valueOf((char)unit)))));
      assertEquals("Resposta da IA com Unicode incompleto",out.path("error").path("message").asText());
      assertFalse(out.has("result"));assertIaRequest(out);
    }
  }

  @Test void limiteExistenteValeParaTextoCombinadoNaoParaCadaBloco() throws Exception {
    String first="A".repeat(400),second="B".repeat(400);
    JsonNode out=run("Chamar IA",base(),Map.of("content",List.of(Map.of("text",first),Map.of("text",second))));
    assertFalse(out.has("error"));assertIaRequest(out);assertEquals(1,out.path("result").size());
    JsonNode row=out.path("result").get(0).path("json");
    assertEquals(first+"\n\n"+"B".repeat(248),row.path("textoResposta").asText());
    assertEquals(650,row.path("textoResposta").asText().length());
    assertEquals(7,row.path("mensagem_origem_id").asInt());assertEquals("qa-types",row.path("message_id_atual").asText());
    assertEquals(JSON.valueToTree(base().get("extraQA")),row.path("extraQA"));
  }


  @ParameterizedTest(name="IA interrompida por limite: {0}")
  @ValueSource(strings={"max_tokens","model_context_window_exceeded"})
  void limiteDeGeracaoRecusaTextoParcialSemFallbackOuRetry(String reason) throws Exception {
    for(boolean ongoing:List.of(false,true)) {
      for(List<Map<String,String>> blocks:List.of(
          List.of(Map.of("type","text","text","Para aplicar corretamente você deve")),
          List.of(Map.of("type","text","text","Primeira parte QA."),Map.of("type","text","text","A proporção indicada é")),
          List.of(Map.of("type","text","text","Texto QA ".repeat(100))))) {
        Map<String,Object> input=base();input.put("conversaEmAndamento",ongoing);
        input.put("historico_recente",ongoing?List.of(Map.of("role","user","content","Histórico QA")):List.of());
        JsonNode original=JSON.valueToTree(input);
        JsonNode out=run("Chamar IA",input,Map.of("stop_reason",reason,"content",blocks));
        assertEquals("Resposta da IA interrompida pelo limite de geração",out.path("error").path("message").asText());
        assertFalse(out.has("result"),"Nenhuma resposta parcial ou fallback segue aos próximos nós");
        assertIaRequest(out);assertEquals(1,out.path("calls").size(),"Uma chamada IA fictícia, sem retry ou WhatsApp");
        assertEquals(350,out.path("calls").get(0).path("body").path("max_tokens").asInt());
        assertEquals(0.25,out.path("calls").get(0).path("body").path("temperature").asDouble());
        assertEquals(original,JSON.valueToTree(input));
      }
    }
  }

  @Test void fimNaturalEFormatoAnteriorMantemBlocosEMetadadosAteRemetenteFicticio() throws Exception {
    for(boolean withReason:List.of(false,true)) {
      Map<String,Object> response=new HashMap<>();
      response.put("content",List.of(Map.of("type","text","text","Resposta completa QA."),Map.of("text","Complemento QA Á 😊.")));
      if(withReason)response.put("stop_reason","end_turn");
      String expected="Resposta completa QA.\n\nComplemento QA Á 😊.";
      JsonNode ai=run("Chamar IA",base(),response);
      assertFalse(ai.has("error"));assertEquals(1,ai.path("result").size());assertIaRequest(ai);
      JsonNode row=ai.path("result").get(0).path("json");assertEquals(expected,row.path("textoResposta").asText());
      for(String name:List.of("Limpar resposta final","Validador final")) {
        JsonNode out=run(name,JSON.convertValue(row,new TypeReference<Map<String,Object>>() {}),sendResponse());
        assertFalse(out.has("error"));assertEquals(1,out.path("result").size());assertEquals(0,out.path("calls").size());
        row=out.path("result").get(0).path("json");assertEquals(expected,row.path("textoResposta").asText());
      }
      assertEquals(7,row.path("mensagem_origem_id").asInt());assertEquals("qa-types",row.path("message_id_atual").asText());
      assertEquals(JSON.valueToTree(base().get("extraQA")),row.path("extraQA"));
      JsonNode sent=run("Enviar mensagem",Map.of("autorizado",true,"dados_envio",JSON.convertValue(row,new TypeReference<Map<String,Object>>() {})),sendResponse());
      assertFalse(sent.has("error"));assertEquals(1,sent.path("calls").size());assertEquals(1,sent.path("result").size());
      assertEquals(expected,sent.path("calls").get(0).path("body").path("text").asText());
      assertTrue(sent.path("result").get(0).path("json").path("enviado").asBoolean());
      assertEquals("qa-types",sent.path("result").get(0).path("json").path("message_id_atual").asText());
    }
  }

  @Test void saudacoesProntasContinuamSemRequisicaoIa() throws Exception {
    for(boolean ongoing:List.of(false,true)) {
      Map<String,Object> input=base();input.put("intencao","saudacao");input.put("conversaEmAndamento",ongoing);
      input.put("historico_recente",ongoing?List.of(Map.of("role","user","content","Histórico QA")):List.of());
      JsonNode out=run("Chamar IA",input,Map.of("stop_reason","max_tokens","content",List.of(Map.of("text","Texto parcial QA"))));
      assertFalse(out.has("error"));assertEquals(0,out.path("calls").size());assertEquals(1,out.path("result").size());
      assertEquals(ongoing?"saudacao_curta_com_contexto":"saudacao_inicial_completa",out.path("result").get(0).path("json").path("origemResposta").asText());
      assertEquals("qa-types",out.path("result").get(0).path("json").path("message_id_atual").asText());
    }
  }


  @ParameterizedTest(name="motivo explícito sem conclusão natural: {0}")
  @ValueSource(strings={"\"tool_use\"","\"pause_turn\"","\"refusal\"","\"stop_sequence\"","\"outro_qa\"","\"\"","\"END_TURN\"","null","false","42","{}","[]"})
  void motivoExplicitoNaoFinalNaoProduzRespostaConsultiva(String reasonJson) throws Exception {
    for(boolean ongoing:List.of(false,true)) {
      for(List<Map<String,String>> blocks:List.of(
          List.of(Map.of("type","text","text","Primeira parte QA.")),
          List.of(Map.of("type","text","text","Trecho válido QA."),Map.of("text","A proporção indicada é")),
          List.of(Map.of("type","text","text","Texto QA ".repeat(100))))) {
        Map<String,Object> input=base();input.put("conversaEmAndamento",ongoing);
        input.put("historico_recente",ongoing?List.of(Map.of("role","user","content","Histórico QA")):List.of());
        JsonNode original=JSON.valueToTree(input);
        JsonNode out=run("Chamar IA",input,Map.of("stop_reason",JSON.readTree(reasonJson),"content",blocks));
        assertEquals("Resposta da IA sem conclusão natural",out.path("error").path("message").asText());
        assertFalse(out.has("result"),"Nenhum texto parcial, fallback ou autorização fabricada");
        assertIaRequest(out);assertEquals(1,out.path("calls").size(),"Uma chamada IA fictícia; sem ferramentas, retry ou envio");
        JsonNode request=out.path("calls").get(0).path("body");
        assertEquals(350,request.path("max_tokens").asInt());assertEquals(0.25,request.path("temperature").asDouble());
        assertEquals("claude-sonnet-4-5-20250929",request.path("model").asText());
        assertFalse(request.has("tools"));assertFalse(request.has("stop_sequences"));
        assertEquals(original,JSON.valueToTree(input));
      }
    }
  }


  @ParameterizedTest(name="IA sem conteúdo visível: U+{0}")
  @ValueSource(ints={0x200B,0x200C,0x200D,0x200E,0x200F,0x202E,0x2060,0x2066,0x00AD})
  void formatacaoSemTextoNaoProduzMensagemVazia(int point) throws Exception {
    String format=String.valueOf((char)point);
    for(boolean ongoing:List.of(false,true)) {
      for(List<Map<String,String>> blocks:List.of(
          List.of(Map.of("type","text","text",format)),
          List.of(Map.of("type","text","text"," \t"+format),Map.of("text",format+"\n"+String.valueOf((char)0))),
          List.of(Map.of("text",format.repeat(800))))) {
        Map<String,Object> input=base();input.put("conversaEmAndamento",ongoing);
        input.put("historico_recente",ongoing?List.of(Map.of("role","user","content","Histórico QA")):List.of());
        JsonNode original=JSON.valueToTree(input);
        JsonNode out=run("Chamar IA",input,Map.of("stop_reason","end_turn","content",blocks));
        assertEquals("Resposta da IA sem conteúdo visível",out.path("error").path("message").asText());
        assertFalse(out.has("result"),"Sem item ou fallback para seguir ao envio");
        assertIaRequest(out);assertEquals(1,out.path("calls").size(),"Sem retry ou envio Evolution");
        assertEquals(350,out.path("calls").get(0).path("body").path("max_tokens").asInt());
        assertEquals(original,JSON.valueToTree(input));
      }
    }
  }

  @Test void textoVisivelDepoisDoCorteNaoLegitimaPrefixoApenasDeFormatacao() throws Exception {
    for(boolean ongoing:List.of(false,true)) {
      Map<String,Object> input=base();input.put("conversaEmAndamento",ongoing);
      input.put("historico_recente",ongoing?List.of(Map.of("role","user","content","Histórico QA")):List.of());
      JsonNode out=run("Chamar IA",input,Map.of("stop_reason","end_turn","content",List.of(
        Map.of("text","\u200B".repeat(700)),Map.of("text","Texto visível QA depois do limite."))));
      assertEquals("Resposta da IA sem conteúdo visível",out.path("error").path("message").asText());
      assertFalse(out.has("result"));assertIaRequest(out);assertEquals(1,out.path("calls").size());
    }
  }

  @Test void formatacaoEmTextoComConteudoEEmojiComJoinerPermaneceLiteralAteRemetenteFicticio() throws Exception {
    String expected="Trecho QA 👩‍💻 A\u200CB A\u2060B \u2066texto\u2069.";
    for(boolean ongoing:List.of(false,true)) {
      Map<String,Object> input=base();input.put("conversaEmAndamento",ongoing);
      input.put("historico_recente",ongoing?List.of(Map.of("role","user","content","Histórico QA")):List.of());
      JsonNode ai=run("Chamar IA",input,Map.of("stop_reason","end_turn","content",List.of(Map.of("type","text","text",expected))));
      assertFalse(ai.has("error"));assertIaRequest(ai);
      JsonNode row=ai.path("result").get(0).path("json");assertEquals(expected,row.path("textoResposta").asText());
      for(String name:List.of("Limpar resposta final","Validador final")) {
        JsonNode out=run(name,JSON.convertValue(row,new TypeReference<Map<String,Object>>() {}),sendResponse());
        assertFalse(out.has("error"));assertEquals(0,out.path("calls").size());assertEquals(1,out.path("result").size());
        row=out.path("result").get(0).path("json");assertEquals(expected,row.path("textoResposta").asText());
      }
      assertEquals(7,row.path("mensagem_origem_id").asInt());assertEquals("qa-types",row.path("message_id_atual").asText());
      assertEquals(JSON.valueToTree(input.get("extraQA")),row.path("extraQA"));
      JsonNode sent=run("Enviar mensagem",Map.of("autorizado",true,"dados_envio",JSON.convertValue(row,new TypeReference<Map<String,Object>>() {})),sendResponse());
      assertFalse(sent.has("error"));assertEquals(1,sent.path("calls").size());assertEquals(1,sent.path("result").size());
      assertEquals(expected,sent.path("calls").get(0).path("body").path("text").asText());
      assertTrue(sent.path("result").get(0).path("json").path("enviado").asBoolean());
      assertEquals("qa-types",sent.path("result").get(0).path("json").path("message_id_atual").asText());
    }
  }

  private static Map<String,Object> base() {
    return new HashMap<>(Map.of("numero","550000000001","intencao","duvida","mensagem","Entrada QA","pushName","Cliente QA",
      "message_id_atual","qa-types","mensagem_origem_id",7,"extraQA",List.of("metadado",2)));
  }
  private static Map<String,?> sendResponse() { return Map.of("key",Map.of("id","qa-sent")); }
  private static void assertIaRequest(JsonNode out) {
    assertEquals(1,out.path("calls").size()); JsonNode call=out.path("calls").get(0);
    assertEquals("POST",call.path("method").asText()); assertEquals("https://api.anthropic.com/v1/messages",call.path("url").asText());
    assertEquals("qa-fake-anthropic-key",call.path("headers").path("x-api-key").asText());
  }
  private static JsonNode run(String name,Map<String,?> input,Map<String,?> response) throws Exception {
    Process p=new ProcessBuilder("node","support/send-message.cjs").redirectErrorStream(true).start();
    try {
      try(var stdin=p.getOutputStream()) { stdin.write(JSON.writeValueAsBytes(Map.of("code",code.get(name),"input",input,
        "http",Map.of("response",response)))); }
      assertTrue(p.waitFor(10,TimeUnit.SECONDS));
      String output=new String(p.getInputStream().readAllBytes(),StandardCharsets.UTF_8); assertEquals(0,p.exitValue(),output);return JSON.readTree(output);
    } finally { if(p.isAlive()) p.destroyForcibly(); }
  }
}
