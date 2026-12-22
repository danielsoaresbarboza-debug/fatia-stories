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

  private JSONObject trabalho(String nome, String id, long criado, int limite) throws Exception {
    Uri u = copiar(nome);
    Cortador.Plano p = Cortador.planejar(c, u, limite * 1_000_000L);
    JSONArray a = new JSONArray();
    long ant = p.partes.get(0)[0];
    for (int i = 0; i < p.partes.size(); i++) {
      long[] x = p.partes.get(i);
      assertEquals("partes emendadas", ant, x[0]); ant = x[1];
      assertTrue("parte passou do limite", x[1] - x[0] <= limite * 1_000_000L);
      assertTrue("parte curta demais", x[1] - x[0] >= 2_900_000L);
      a.put(new JSONObject().put("n", i + 1).put("ini", x[0]).put("fim", x[1]).put("lote", i / 10 + 1).put("estado", "pendente"));
    }
    JSONObject t = new JSONObject().put("id", id).put("criado", criado).put("uri", u.toString()).put("nome", nome)
        .put("bytes", new File(u.getPath()).length()).put("durMs", p.durUs / 1000).put("limite", limite).put("partes", a);
    Dados.incluir(c, t);
    return t;
  }

  private void cortar(String nome, String id, long criado, int limite) throws Exception {
    trabalho(nome, id, criado, limite);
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
    try { Cortador.planejar(c, Uri.fromFile(f), 58_000_000L); fail(); } catch (Cortador.Falha e) { assertNotNull(e.getMessage()); }
  }
}
