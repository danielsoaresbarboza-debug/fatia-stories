package br.fatia.stories;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Environment;
import android.os.StatFs;
import android.provider.MediaStore;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Lista de trabalhos e ajustes (só neste aparelho) e as partes na galeria. */
final class Dados {
  static final int LOTE = 10;
  static final String PASTA = Environment.DIRECTORY_MOVIES + "/Stories";
  private static final Object TRAVA = new Object();
  interface Muda { void em(JSONObject trabalho) throws JSONException; }

  static SharedPreferences sp(Context c) { return c.getApplicationContext().getSharedPreferences("fatia", Context.MODE_PRIVATE); }

  static JSONObject cfg(Context c) {
    try { return new JSONObject(sp(c).getString("cfg", "{\"limite\":58}")); } catch (JSONException e) { return new JSONObject(); }
  }
  /** Trabalhos da 0.1.0 tinham um vídeo só, com os dados soltos no próprio trabalho. */
  private static JSONArray migrar(JSONArray l) throws JSONException {
    for (int i = 0; i < l.length(); i++) {
      JSONObject t = l.getJSONObject(i);
      if (t.has("fontes")) continue;
      JSONArray p = t.getJSONArray("partes");
      for (int k = 0; k < p.length(); k++) p.getJSONObject(k).put("f", 0).put("modo", k == p.length() - 1 ? Cortador.FINAL : Cortador.MEIO);
      t.put("fontes", new JSONArray().put(new JSONObject().put("uri", t.opt("uri")).put("nome", t.opt("nome")).put("bytes", t.opt("bytes"))
          .put("durMs", t.opt("durMs")).put("info", t.opt("info")).put("ini", 0).put("fim", 0)));
    }
    return l;
  }
  static JSONArray trabalhos(Context c) {
    synchronized (TRAVA) {
      try { return migrar(new JSONArray(sp(c).getString("trabalhos", "[]"))); } catch (JSONException e) { return new JSONArray(); }
    }
  }
  static JSONObject trabalho(Context c, String id) {
    JSONArray l = trabalhos(c);
    for (int i = 0; i < l.length(); i++) if (id.equals(l.optJSONObject(i).optString("id"))) return l.optJSONObject(i);
    return null;
  }
  static void incluir(Context c, JSONObject t) {
    synchronized (TRAVA) {
      JSONArray v = trabalhos(c), n = new JSONArray().put(t);
      for (int i = 0; i < v.length(); i++) {
        JSONObject o = v.optJSONObject(i);
        // Guarda os 20 últimos, mas nunca esquece um que ainda tem partes na galeria.
        if (n.length() < 20 || temPartes(o)) n.put(o);
      }
      sp(c).edit().putString("trabalhos", n.toString()).commit();
    }
  }
  static void mudar(Context c, String id, Muda m) {
    synchronized (TRAVA) {
      JSONArray l = trabalhos(c);
      for (int i = 0; i < l.length(); i++) {
        JSONObject t = l.optJSONObject(i);
        if (id.equals(t.optString("id"))) try { m.em(t); } catch (JSONException e) { throw new IllegalStateException(e); }
      }
      sp(c).edit().putString("trabalhos", l.toString()).commit();
    }
  }
  static void remover(Context c, String id) {
    synchronized (TRAVA) {
      JSONArray l = trabalhos(c), n = new JSONArray();
      for (int i = 0; i < l.length(); i++) if (!id.equals(l.optJSONObject(i).optString("id"))) n.put(l.optJSONObject(i));
      sp(c).edit().putString("trabalhos", n.toString()).commit();
    }
  }
  private static boolean temPartes(JSONObject t) {
    JSONArray p = t.optJSONArray("partes");
    for (int i = 0; p != null && i < p.length(); i++) if ("pronta".equals(p.optJSONObject(i).optString("estado"))) return true;
    return false;
  }

  static long livre() { return new StatFs(Environment.getExternalStorageDirectory().getPath()).getAvailableBytes(); }

  static Uri criarParte(Context c, int n, int total, long criado) throws IOException {
    ContentValues v = new ContentValues();
    String quando = new SimpleDateFormat("ddMM_HHmmss", Locale.ROOT).format(new Date(criado));
    v.put(MediaStore.MediaColumns.DISPLAY_NAME, String.format(Locale.ROOT, "Story_%s_%02dde%02d.mp4", quando, n, total));
    v.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
    v.put(MediaStore.MediaColumns.RELATIVE_PATH, PASTA);
    v.put(MediaStore.MediaColumns.IS_PENDING, 1);
    v.put(MediaStore.MediaColumns.DATE_TAKEN, System.currentTimeMillis());
    Uri u = c.getContentResolver().insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
    if (u == null) throw new IOException("A galeria não aceitou o arquivo.");
    sp(c).edit().putString("pendente", u.toString()).commit();
    return u;
  }
  static void publicar(Context c, Uri u) {
    ContentValues v = new ContentValues();
    v.put(MediaStore.MediaColumns.IS_PENDING, 0);
    c.getContentResolver().update(u, v, null, null);
    sp(c).edit().remove("pendente").commit();
  }
  /** Só apaga itens que o próprio app criou: o Android recusa os demais. */
  static boolean apagar(Context c, String uri) {
    try { c.getContentResolver().delete(Uri.parse(uri), null, null); return !existe(c, uri); }
    catch (RuntimeException e) { return false; }
  }
  static boolean existe(Context c, String uri) {
    ContentResolver r = c.getContentResolver();
    try (android.database.Cursor q = r.query(Uri.parse(uri), new String[]{MediaStore.MediaColumns._ID}, null, null, null)) {
      return q != null && q.moveToFirst();
    } catch (RuntimeException e) { return false; }
  }
  /** Parte que ficou pela metade porque o app foi encerrado. */
  static void limparPendente(Context c) {
    String u = sp(c).getString("pendente", null);
    if (u != null) { apagar(c, u); sp(c).edit().remove("pendente").commit(); }
  }
  /** Marca o que foi apagado por fora, pela galeria. */
  static void conferir(Context c) {
    JSONArray l = trabalhos(c);
    for (int i = 0; i < l.length(); i++) {
      JSONObject t = l.optJSONObject(i);
      if (!temPartes(t)) continue;
      mudar(c, t.optString("id"), x -> {
        JSONArray p = x.getJSONArray("partes");
        for (int k = 0; k < p.length(); k++) {
          JSONObject o = p.getJSONObject(k);
          if ("pronta".equals(o.optString("estado")) && !existe(c, o.optString("uri"))) o.put("estado", "apagada");
        }
      });
    }
  }
  private Dados() {}
}
