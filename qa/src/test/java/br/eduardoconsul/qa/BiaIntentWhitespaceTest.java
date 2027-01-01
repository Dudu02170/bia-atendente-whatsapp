package br.eduardoconsul.qa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class BiaIntentWhitespaceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static String code;

  @BeforeAll static void loadCode() throws Exception {
    for (JsonNode node : JSON.readTree(Files.readString(Path.of("../workflows/bia-atendimento.json"))).path("nodes")) {
      if ("Detectar intenção".equals(node.path("name").asText())) {
        assertEquals("n8n-nodes-base.code", node.path("type").asText());
        code = "const $json = $input.first().json;\n" + node.path("parameters").path("jsCode").asText();
      }
    }
    assertNotNull(code);
  }

  @ParameterizedTest
  @ValueSource(strings = {"Quais\nprodutos", "Quero\tver os produtos", "Conhecer   os   produtos"})
  void catalogoReconheceEspacosSemAlterarMensagem(String message) throws Exception {
    verify(message, "catalogo_produtos");
  }

  @ParameterizedTest
  @ValueSource(strings = {"Olá tenho\tinteresse e queria saber mais informações", "Tenho interesse e queria\nsaber mais informações"})
  void leadFacebookReconheceEspacosSemAlterarMensagem(String message) throws Exception {
    verify(message, "lead_facebook_inicial");
  }

  @ParameterizedTest
  @ValueSource(strings = {"  Café 👩‍💻 <b>QA</b>\nPreferência literal  "})
  void textoGeralPermaneceLiteral(String message) throws Exception {
    verify(message, "atendimento_geral");
  }


  @ParameterizedTest
  @ValueSource(strings = {"Você catalogou meu pedido?", "Quem descatalogou o item?", "Já recatalogou a solicitação?"})
  void verboNaoEUmPedidoDeCatalogo(String message) throws Exception {
    verify(message, "atendimento_geral");
  }

  @ParameterizedTest
  @ValueSource(strings = {"Pode enviar o catálogo?", "Quero os catálogos.", "CATALOGO"})
  void catalogoSingularPluralEAcentuadoContinuaReconhecido(String message) throws Exception {
    verify(message, "catalogo_produtos");
  }

  @ParameterizedTest
  @ValueSource(strings = {"Oi,bom dia!", "Olá:tudo bem?", "Bom dia;tudo bem!"})
  void pontuacaoEntreSaudacoesSeparaPalavrasSemAlterarMensagem(String message) throws Exception {
    verify(message, "saudacao");
  }

  @ParameterizedTest
  @ValueSource(strings = {"b.o.m d.i.a", "o.i"})
  void pontuacaoNaoConcatenaLetrasParaInventarSaudacao(String message) throws Exception {
    verify(message, "atendimento_geral");
  }

  private static void verify(String message, String intent) throws Exception {
    ObjectNode input = JSON.createObjectNode().put("mensagem_atual", message).put("remoteJid", "550000000001@s.whatsapp.net");
    input.putObject("metadataQA").put("preservar", true);
    JsonNode original = input.deepCopy();
    Process process = new ProcessBuilder("node", "support/input-filter.cjs").start();
    process.getOutputStream().write(JSON.writeValueAsBytes(Map.of("code", code, "input", input)));
    process.getOutputStream().close();
    assertTrue(process.waitFor(10, TimeUnit.SECONDS), "Code isolado não terminou");
    String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
    assertEquals(0, process.exitValue(), stderr);
    JsonNode result = JSON.readTree(stdout);
    assertEquals(1, result.size());
    ObjectNode expected = input.deepCopy();
    String normalized = java.text.Normalizer.normalize(message.toLowerCase(java.util.Locale.ROOT), java.text.Normalizer.Form.NFD)
      .replaceAll("[\\u0300-\\u036f]", "").replaceAll("\\s+", " ").trim();
    expected.put("mensagem_detectada", message).put("texto_normalizado", normalized).put("intencao", intent).putNull("segmentoDetalhe");
    assertEquals(expected, result.get(0).path("json"));
    assertEquals(original, input);
  }
}
