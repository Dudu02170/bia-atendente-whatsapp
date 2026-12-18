package br.eduardoconsul.qa;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;
import java.nio.file.*;
import java.sql.*;
import static org.junit.jupiter.api.Assertions.*;

class BiaDatabaseTest {
  @Test void schemaInicializaBancoVazioEAplicaIntegridade() throws Exception {
    // Sempre um PostgreSQL descartável, sem ler .env ou URLs externas.
    try(var pg=new PostgreSQLContainer("postgres:16-alpine").withDatabaseName("bia_qa").withUsername("qa").withPassword("qa-local-only")) {
      pg.start();
      try(var c=DriverManager.getConnection(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword());var s=c.createStatement()) {
        String sql=Files.readString(Path.of("../sql/01-schema.sql"));
        assertDoesNotThrow(()->s.execute(sql),
          "O schema do repositório deve inicializar um banco vazio. Confira a função atualizar_timestamp usada pelo gatilho.");
        s.executeUpdate("INSERT INTO leads (telefone) VALUES ('550000000001')");
        try(var rs=s.executeQuery("SELECT status,bot_ativo,experiencia_resina,criado_em FROM leads WHERE telefone='550000000001'")) {
          assertTrue(rs.next());assertEquals("novo",rs.getString("status"));
          assertTrue(rs.getBoolean("bot_ativo"));assertFalse(rs.getBoolean("experiencia_resina"));assertNotNull(rs.getTimestamp("criado_em"));
        }
        assertSqlState(s,"23505","INSERT INTO leads (telefone) VALUES ('550000000001')");
        assertSqlState(s,"23502","INSERT INTO leads (telefone) VALUES (NULL)");
        assertSqlState(s,"23503","INSERT INTO mensagens (lead_id,telefone,direcao,conteudo) VALUES (-1,'550000000001','entrada','QA')");
        s.executeUpdate("INSERT INTO mensagens_whatsapp (telefone,role,mensagem,message_id) VALUES ('550000000001','user','QA','qa-id')");
        assertSqlState(s,"23505","INSERT INTO mensagens_whatsapp (telefone,role,mensagem,message_id) VALUES ('550000000001','user','QA','qa-id')");
      }
    }
  }
  @Test void editarLeadAtualizaTimestampEPreservaCriacaoEOutrosRegistros() throws Exception {
    try(var pg=new PostgreSQLContainer("postgres:16-alpine").withDatabaseName("bia_qa").withUsername("qa").withPassword("qa-local-only")) {
      pg.start();
      try(var c=DriverManager.getConnection(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword());var s=c.createStatement()) {
        s.execute(Files.readString(Path.of("../sql/01-schema.sql")));
        // Datas fixas evitam sleeps e garantem que um gatilho inerte não passe.
        s.executeUpdate("""
          INSERT INTO leads (telefone,nome,cidade,criado_em,atualizado_em) VALUES
          ('550000000001','Lead QA','Cidade QA',TIMESTAMP '2000-01-01 00:00:00',TIMESTAMP '2000-01-01 00:00:00'),
          ('550000000002','Outro QA','Outra cidade',TIMESTAMP '2000-01-01 00:00:00',TIMESTAMP '2000-01-01 00:00:00')
          """);
        c.setAutoCommit(false);
        assertEquals(1,s.executeUpdate("""
          UPDATE leads SET nome='Lead QA editado',atualizado_em=TIMESTAMP '1999-01-01 00:00:00'
          WHERE telefone='550000000001'
          """));
        try(var rs=s.executeQuery("""
          SELECT nome,cidade,status,bot_ativo,criado_em,atualizado_em,
                 CURRENT_TIMESTAMP::timestamp AS esperado
          FROM leads WHERE telefone='550000000001'
          """)) {
          assertTrue(rs.next());
          assertEquals("Lead QA editado",rs.getString("nome"));
          assertEquals("Cidade QA",rs.getString("cidade"));
          assertEquals("novo",rs.getString("status"));assertTrue(rs.getBoolean("bot_ativo"));
          assertEquals(Timestamp.valueOf("2000-01-01 00:00:00"),rs.getTimestamp("criado_em"));
          assertEquals(rs.getTimestamp("esperado"),rs.getTimestamp("atualizado_em"),
            "O gatilho deve usar o horário do banco na transação, mesmo com timestamp enviado pelo cliente");
          assertTrue(rs.getTimestamp("atualizado_em").after(rs.getTimestamp("criado_em")));
        }
        try(var rs=s.executeQuery("SELECT nome,atualizado_em FROM leads WHERE telefone='550000000002'")) {
          assertTrue(rs.next());assertEquals("Outro QA",rs.getString("nome"));
          assertEquals(Timestamp.valueOf("2000-01-01 00:00:00"),rs.getTimestamp("atualizado_em"));
        }
        try(var rs=s.executeQuery("SELECT count(*) FROM leads")) {
          assertTrue(rs.next());assertEquals(2,rs.getInt(1));
        }
        c.commit();
      }
    }
  }
  @Test void postgresRecusaNulEPreservaMensagemValidaSemInsercaoParcial() throws Exception {
    try(var pg=new PostgreSQLContainer("postgres:16-alpine").withDatabaseName("bia_qa").withUsername("qa").withPassword("qa-local-only")) {
      pg.start();
      try(var c=DriverManager.getConnection(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword());var s=c.createStatement()) {
        s.execute(Files.readString(Path.of("../sql/01-schema.sql")));
        String valid="Olá D'Ávila QA\nLinha\t😊";
        try(var insert=c.prepareStatement("INSERT INTO mensagens_whatsapp (telefone,role,mensagem,message_id) VALUES (?,'user',?,?)")) {
          insert.setString(1,"550000000001");insert.setString(2,valid);insert.setString(3,"qa-valid-nul-check");
          assertEquals(1,insert.executeUpdate());
          insert.setString(2,"Antes"+(char)0+"Depois");insert.setString(3,"qa-invalid-nul-check");
          SQLException error=assertThrows(SQLException.class,()->insert.executeUpdate());
          assertEquals("22021",error.getSQLState());
        }
        try(var rs=s.executeQuery("SELECT mensagem,message_id FROM mensagens_whatsapp ORDER BY id")) {
          assertTrue(rs.next());assertEquals(valid,rs.getString("mensagem"));assertEquals("qa-valid-nul-check",rs.getString("message_id"));
          assertFalse(rs.next(),"Entrada recusada não cria uma linha parcial nem altera a válida");
        }
      }
    }
  }
  @Test void telefoneDeVinteCaracteresPersisteEExcessoNaoCriaLinhaParcial() throws Exception {
    try(var pg=new PostgreSQLContainer("postgres:16-alpine").withDatabaseName("bia_qa").withUsername("qa").withPassword("qa-local-only")) {
      pg.start();
      try(var c=DriverManager.getConnection(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword());var s=c.createStatement()) {
        s.execute(Files.readString(Path.of("../sql/01-schema.sql")));
        String valid="5".repeat(20),invalid="5".repeat(21);
        try(var lead=c.prepareStatement("INSERT INTO leads (telefone,nome) VALUES (?,'Lead limite QA')");
            var history=c.prepareStatement("INSERT INTO mensagens (telefone,direcao,conteudo) VALUES (?,'entrada','Conteúdo limite QA')")) {
          lead.setString(1,valid);assertEquals(1,lead.executeUpdate());
          history.setString(1,valid);assertEquals(1,history.executeUpdate());
          lead.setString(1,invalid);SQLException leadError=assertThrows(SQLException.class,()->lead.executeUpdate());
          assertEquals("22001",leadError.getSQLState());
          history.setString(1,invalid);SQLException historyError=assertThrows(SQLException.class,()->history.executeUpdate());
          assertEquals("22001",historyError.getSQLState());
        }
        try(var rs=s.executeQuery("SELECT telefone,nome FROM leads ORDER BY id")) {
          assertTrue(rs.next());assertEquals(valid,rs.getString("telefone"));assertEquals("Lead limite QA",rs.getString("nome"));assertFalse(rs.next());
        }
        try(var rs=s.executeQuery("SELECT telefone,direcao,conteudo FROM mensagens ORDER BY id")) {
          assertTrue(rs.next());assertEquals(valid,rs.getString("telefone"));assertEquals("entrada",rs.getString("direcao"));
          assertEquals("Conteúdo limite QA",rs.getString("conteudo"));assertFalse(rs.next(),"Excesso não trunca nem deixa histórico parcial");
        }
      }
    }
  }

  @Test void jsonbRecusaSurrogatesIsoladosEPreservaParesSemLinhaParcial() throws Exception {
    try(var pg=new PostgreSQLContainer("postgres:16-alpine").withDatabaseName("bia_qa").withUsername("qa").withPassword("qa-local-only")) {
      pg.start();
      try(var c=DriverManager.getConnection(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword());var s=c.createStatement()) {
        s.execute(Files.readString(Path.of("../sql/01-schema.sql")));
        // Escapes ASCII chegam ao parser jsonb sem substituição de caracteres pelo JDBC.
        String valid="{\"texto\":\"Olá \\ud83d\\ude0a \\ud800\\udc00 \\udbff\\udfff\"}";
        try(var insert=c.prepareStatement("INSERT INTO mensagens_whatsapp (telefone,role,mensagem,message_id) SELECT '550000000001','user',?::jsonb->>'texto',?")) {
          insert.setString(1,valid);insert.setString(2,"qa-valid-unicode");assertEquals(1,insert.executeUpdate());
          int index=0;
          for(String escaped:new String[]{"\\ud800","\\udc00","\\udc00\\ud800","\\ud800\\ud800"}) {
            insert.setString(1,"{\"texto\":\"Antes"+escaped+"Depois\"}");insert.setString(2,"qa-invalid-unicode-"+(++index));
            SQLException error=assertThrows(SQLException.class,()->insert.executeUpdate());
            assertEquals("22P02",error.getSQLState(),"Unicode incompleto não é jsonb textual válido");
          }
        }
        try(var rs=s.executeQuery("SELECT mensagem,message_id FROM mensagens_whatsapp ORDER BY id")) {
          assertTrue(rs.next());assertEquals("Olá 😊 𐀀 􏿿",rs.getString("mensagem"));
          assertEquals("qa-valid-unicode",rs.getString("message_id"));
          assertFalse(rs.next(),"Recusa não cria linhas parciais nem modifica texto Unicode válido");
        }
      }
    }
  }

  private static void assertSqlState(Statement statement,String state,String sql) {
    SQLException error=assertThrows(SQLException.class,()->statement.executeUpdate(sql));
    assertEquals(state,error.getSQLState());
  }
}
