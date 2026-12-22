package br.fatia.stories;

import static org.junit.Assert.*;

import android.content.Context;
import android.net.Uri;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Corta vídeos de verdade no Android. O ci/conferir.py compara depois as partes com o original, quadro a quadro. */
@RunWith(AndroidJUnit4.class)
public class CorteTest {
  private final Context c = InstrumentationRegistry.getInstrumentation().getTargetContext();

  private Uri copiar(String nome) throws Exception {
    File f = new File(c.getFilesDir(), nome);
    try (InputStream in = InstrumentationRegistry.getInstrumentation().getContext().getAssets().open(nome); OutputStream o = new FileOutputStream(f)) {
      byte[] b = new byte[65536]; int n; while ((n = in.read(b)) > 0) o.write(b, 0, n);
    }
    return Uri.fromFile(f);
  }

  private JSONObject trabalho(String nome, String id, long criado, int limite) throws Exception { return trabalho(new String[]{nome}, id, criado, limite, 0, 0, false); }

  private JSONObject trabalho(String[] nomes, String id, long criado, int limite, long de, long ate, boolean pausa) throws Exception {
    JSONArray a = new JSONArray(), fs = new JSONArray();
    for (String nome : nomes) {
      Uri u = copiar(nome);
      Cortador.Plano p = Cortador.planejar(c, u, limite * 1_000_000L, de, ate, pausa);
      if (pausa) assertEquals("todo corte em pausa", p.partes.size() - 1, p.naPausa);
      long ant = p.partes.get(0)[0];
      for (long[] x : p.partes) {
        assertEquals("partes emendadas", ant, x[0]); ant = x[1];
        assertTrue("parte passou do limite", x[1] - x[0] <= limite * 1_000_000L);
        assertTrue("parte curta demais", x[1] - x[0] >= 2_900_000L);
        a.put(new JSONObject().put("n", a.length() + 1).put("f", fs.length()).put("ini", x[0]).put("fim", x[1]).put("modo", x[2]).put("lote", a.length() / 10 + 1).put("estado", "pendente"));
      }
      fs.put(new JSONObject().put("uri", u.toString()).put("nome", nome).put("bytes", new File(u.getPath()).length()).put("durMs", p.durUs / 1000));
    }
    JSONObject t = new JSONObject().put("id", id).put("criado", criado).put("nome", nomes[0]).put("limite", limite).put("fontes", fs).put("partes", a);
    Dados.incluir(c, t);
    return t;
  }

  private void cortar(String nome, String id, long criado, int limite) throws Exception { trabalho(nome, id, criado, limite); executar(id); }

  private void executar(String id) throws Exception {
    CorteService.cancelar = false; CorteService.feitas = 0;
    CorteService.executar(c, id, 0, () -> {});
    JSONObject t = Dados.trabalho(c, id);
    assertFalse(t.optString("erro"), t.has("erro"));
    JSONArray p = t.getJSONArray("partes");
    for (int i = 0; i < p.length(); i++) assertEquals("pronta", p.getJSONObject(i).getString("estado"));
  }

  @Test public void h264() throws Exception { cortar("h264.mp4", "h264", 1_000_000_000_000L, 58); }
  @Test public void hevcComSobraCurta() throws Exception { cortar("hevc.mp4", "hevc", 1_100_000_000_000L, 58); }
  @Test public void quadrosB() throws Exception { cortar("bframes.mp4", "bframes", 1_200_000_000_000L, 20); }
  @Test public void semAudio() throws Exception { cortar("mudo.mp4", "mudo", 1_300_000_000_000L, 20); }

  @Test public void osmo1080p30() throws Exception { cortar("osmo1080.mp4", "o1080", 1_600_000_000_000L, 20); }
  @Test public void osmo2k24() throws Exception { cortar("osmo2k.mp4", "o2k", 1_610_000_000_000L, 20); }

  /** fala.mp4: 1,3 s de som e 0,7 s de silêncio, repetindo. */
  @Test public void cortaNaPausa() throws Exception {
    JSONObject t = trabalho(new String[]{"fala.mp4"}, "fala", 1_620_000_000_000L, 20, 0, 0, true);
    JSONArray p = t.getJSONArray("partes");
    for (int i = 1; i < p.length(); i++) { double r = p.getJSONObject(i).getLong("ini") / 1e6 % 2; assertTrue("corte em " + r, r > 1.32 && r < 1.98); }
    executar("fala");
  }
  @Test public void semPausaCortaPeloTempo() throws Exception {
    Cortador.Plano p = Cortador.planejar(c, copiar("h264.mp4"), 20_000_000L, 0, 0, true);
    assertEquals(0, p.naPausa); assertTrue(p.partes.size() > 5);
  }
  @Test public void variosVideosEmSequencia() throws Exception {
    trabalho(new String[]{"mudo.mp4", "bframes.mp4"}, "varios", 1_630_000_000_000L, 20, 0, 0, false); executar("varios");
  }
  @Test public void aparado() throws Exception {
    JSONObject t = trabalho(new String[]{"hevc.mp4"}, "apara", 1_640_000_000_000L, 20, 5_400_000L, 50_250_000L, false);
    JSONArray p = t.getJSONArray("partes");
    assertEquals(5.4e6, p.getJSONObject(0).getLong("ini"), 0.6e6);
    assertEquals(50_250_000L, p.getJSONObject(p.length() - 1).getLong("fim"));
    executar("apara");
  }
  @Test public void trabalhoDaVersaoAnterior() throws Exception {
    Dados.sp(c).edit().putString("trabalhos", "[{\"id\":\"v1\",\"uri\":\"file:///x\",\"nome\":\"a\",\"bytes\":9,\"durMs\":100,\"info\":{},\"partes\":[{\"n\":1,\"estado\":\"apagada\"},{\"n\":2,\"estado\":\"apagada\"}]}]").commit();
    JSONObject t = Dados.trabalho(c, "v1");
    assertEquals("file:///x", t.getJSONArray("fontes").getJSONObject(0).getString("uri"));
    assertEquals(Cortador.FINAL, t.getJSONArray("partes").getJSONObject(1).getInt("modo"));
  }

  @Test public void cancelarNaoDeixaResto() throws Exception {
    trabalho("h264.mp4", "canc", 1_400_000_000_000L, 20);
    CorteService.feitas = 0; CorteService.cancelar = false;
    CorteService.executar(c, "canc", 0, () -> { if (CorteService.feitas == 2) CorteService.cancelar = true; });
    CorteService.cancelar = false;
    JSONArray p = Dados.trabalho(c, "canc").getJSONArray("partes");
    for (int i = 0; i < p.length(); i++) assertEquals("pendente", p.getJSONObject(i).getString("estado"));
    try (android.database.Cursor q = c.getContentResolver().query(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, null, "_display_name LIKE ?", new String[]{"Story_" + new java.text.SimpleDateFormat("ddMM_HHmmss", java.util.Locale.ROOT).format(new java.util.Date(1_400_000_000_000L)) + "%"}, null)) { assertEquals(0, q.getCount()); }
    assertNull(Dados.sp(c).getString("pendente", null));
  }

  @Test public void apagarSoAsPartes() throws Exception {
    cortar("mudo.mp4", "apg", 1_500_000_000_000L, 20);
    JSONArray p = Dados.trabalho(c, "apg").getJSONArray("partes");
    for (int i = 0; i < p.length(); i++) assertTrue(Dados.apagar(c, p.getJSONObject(i).getString("uri")));
    assertTrue(new File(c.getFilesDir(), "mudo.mp4").exists());
  }

  @Test public void arquivoQueNaoEVideo() throws Exception {
    File f = new File(c.getFilesDir(), "x.mp4");
    try (OutputStream o = new FileOutputStream(f)) { o.write(new byte[5000]); }
    try { Cortador.planejar(c, Uri.fromFile(f), 58_000_000L, 0, 0, true); fail(); } catch (Cortador.Falha e) { assertNotNull(e.getMessage()); }
  }
}
