package br.fatia.stories;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Insets;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.util.Base64;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class MainActivity extends Activity {
  private static final int ESCOLHER = 1;
  private WebView web;
  private boolean aguardando, visivel;       // seletor aberto: não atualizar o app agora
  private volatile int pedido, quadroPedido;
  private volatile JSONObject atual;         // vídeo escolhido, ainda sem cortar
  private final ExecutorService fila = Executors.newSingleThreadExecutor(), minis = Executors.newSingleThreadExecutor(), rede = Executors.newSingleThreadExecutor();

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    if (CorteService.rodando == null) Dados.limparPendente(this);
    FrameLayout raiz = new FrameLayout(this);
    raiz.setBackgroundColor(0xFF0B0D14);
    web = new WebView(this);
    web.setBackgroundColor(0xFF0B0D14);
    web.setOverScrollMode(WebView.OVER_SCROLL_NEVER);
    web.getSettings().setJavaScriptEnabled(true);
    web.getSettings().setTextZoom(100);
    web.getSettings().setBlockNetworkLoads(true);
    web.setWebViewClient(new WebViewClient() {
      @Override public boolean shouldOverrideUrlLoading(WebView v, android.webkit.WebResourceRequest r) { return true; }
    });
    web.addJavascriptInterface(new Ponte(), "App");
    raiz.addView(web);
    raiz.setOnApplyWindowInsetsListener((v, in) -> {
      if (Build.VERSION.SDK_INT >= 30) {
        Insets s = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        v.setPadding(s.left, s.top, s.right, s.bottom);
      } else v.setPadding(0, in.getSystemWindowInsetTop(), 0, in.getSystemWindowInsetBottom());
      return in;
    });
    setContentView(raiz);
    web.loadUrl("file:///android_asset/index.html");
    rede.execute(() -> evento("versao", texto("r", Atualizador.procurar(this))));
  }

  @Override protected void onStart() {
    super.onStart();
    visivel = true; aguardando = false;
    CorteService.aoMudar = () -> evento("corte", corte());
    fila.execute(() -> { Dados.conferir(this); evento("estado", null); });
  }

  @Override protected void onStop() {
    super.onStop();
    visivel = false;
    // Hora boa para se atualizar sozinho: ninguém olhando, nada cortando, nenhum seletor aberto.
    if (!aguardando && !isChangingConfigurations() && CorteService.rodando == null && Atualizador.pronta > 0 && Atualizador.semPerguntar(this))
      rede.execute(() -> { if (!visivel && CorteService.rodando == null) try { Atualizador.instalar(this); } catch (Exception ignored) {} });
  }

  @Override protected void onDestroy() {
    CorteService.aoMudar = null;
    fila.shutdown(); minis.shutdownNow(); rede.shutdown();
    web.destroy();
    super.onDestroy();
  }

  @SuppressWarnings("deprecation")
  @Override public void onBackPressed() {
    web.evaluateJavascript("window.UI&&UI.voltar()", r -> { if (!"true".equals(r)) moveTaskToBack(true); });
  }

  private void evento(String tipo, JSONObject d) {
    runOnUiThread(() -> { if (!isDestroyed()) web.evaluateJavascript("window.UI&&UI.ev(" + JSONObject.quote(tipo) + "," + (d == null ? "null" : d) + ")", null); });
  }
  private static JSONObject texto(String k, Object v) {
    try { return new JSONObject().put(k, v); } catch (JSONException e) { return new JSONObject(); }
  }
  private JSONObject corte() {
    String id = CorteService.rodando;
    try { return new JSONObject().put("id", id == null ? JSONObject.NULL : id).put("feitas", CorteService.feitas).put("total", CorteService.total).put("fracao", CorteService.fracao); }
    catch (JSONException e) { return new JSONObject(); }
  }
  private void erro(String m) { evento("erro", texto("m", m)); }

  @Override protected void onActivityResult(int rq, int rs, Intent d) {
    aguardando = false;
    if (rq != ESCOLHER || rs != RESULT_OK || d == null) return;
    ArrayList<Uri> l = new ArrayList<>();
    if (d.getClipData() != null) for (int i = 0; i < d.getClipData().getItemCount(); i++) l.add(d.getClipData().getItemAt(i).getUri());
    else if (d.getData() != null) l.add(d.getData());
    if (l.isEmpty()) return;
    for (Uri u : l) try { getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (SecurityException ignored) {}
    evento("lendo", null);
    final int v = ++pedido;
    fila.execute(() -> {
      try {
        ArrayList<JSONObject> fs = new ArrayList<>();
        for (Uri u : l) fs.add(ficha(u));
        // Ordem da gravação; o nome desempata.
        fs.sort(Comparator.comparing((JSONObject o) -> o.optString("data")).thenComparing(o -> o.optString("nome")));
        JSONObject cfg = Dados.cfg(this);
        planejar(new JSONArray(fs), cfg.optInt("limite", 58), cfg.optBoolean("pausa", true), v);
      } catch (JSONException e) { erro("Não consegui ler os vídeos."); }
    });
  }

  private JSONObject ficha(Uri u) throws JSONException {
    String nome = "Vídeo", data = ""; long bytes = 0;
    try (Cursor q = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
      if (q != null && q.moveToFirst()) { if (!q.isNull(0)) nome = q.getString(0); bytes = q.getLong(1); }
    } catch (RuntimeException ignored) {}
    try (MediaMetadataRetriever m = new MediaMetadataRetriever()) {
      m.setDataSource(this, u);
      String x = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE);
      if (x != null) data = x;
    } catch (Exception ignored) {}
    return new JSONObject().put("uri", u.toString()).put("nome", nome).put("bytes", bytes).put("data", data).put("ini", 0).put("fim", 0);
  }

  /** fontes: vídeos na ordem de postar; ini/fim em µs, fim 0 = até o final. */
  private void planejar(JSONArray fontes, int limite, boolean pausa, int v) {
    String nome = "";
    try {
      JSONArray partes = new JSONArray(); int n = 0, naPausa = 0; long dur = 0, bytes = 0;
      for (int k = 0; k < fontes.length(); k++) {
        if (v != pedido) return;                          // já há um pedido mais novo na fila
        JSONObject f = fontes.getJSONObject(k); nome = f.optString("nome");
        Cortador.Plano p = Cortador.planejar(this, Uri.parse(f.getString("uri")), limite * 1_000_000L, f.optLong("ini"), f.optLong("fim"), pausa);
        f.put("durMs", Math.max(1, p.durUs / 1000)).put("info", new JSONObject().put("codec", p.codec).put("l", p.largura).put("a", p.altura).put("fps", p.fps)
            .put("cor", p.corInfo).put("chave", p.chaveSeg).put("audio", p.temAudio));
        long usado = p.partes.get(p.partes.size() - 1)[1] - p.partes.get(0)[0];
        dur += usado / 1000; bytes += (long) (f.optLong("bytes") * Math.min(1, usado / (double) p.durUs)); naPausa += p.naPausa;
        for (long[] x : p.partes) {
          partes.put(new JSONObject().put("n", n + 1).put("f", k).put("ini", x[0]).put("fim", x[1]).put("modo", x[2]).put("lote", n / Dados.LOTE + 1).put("estado", "pendente"));
          n++;
        }
      }
      if (v != pedido) return;
      long agora = System.currentTimeMillis();
      String titulo = fontes.getJSONObject(0).optString("nome") + (fontes.length() > 1 ? " e mais " + (fontes.length() - 1) : "");
      JSONObject t = new JSONObject().put("id", Long.toString(agora)).put("criado", agora).put("nome", titulo).put("bytes", bytes).put("durMs", dur)
          .put("limite", limite).put("pausa", pausa).put("naPausa", naPausa).put("fontes", fontes).put("partes", partes);
      atual = t;
      evento("plano", new JSONObject(t.toString()).put("livre", Dados.livre()));
    } catch (Cortador.Falha e) { erro((fontes.length() > 1 ? nome + ": " : "") + e.getMessage()); }
    catch (Exception e) { erro("Não consegui ler " + (nome.isEmpty() ? "o vídeo" : nome) + ". " + (e.getMessage() == null ? "" : e.getMessage())); }
  }

  private String mini(String uri, boolean parte) {
    try {
      Bitmap b;
      try (MediaMetadataRetriever m = new MediaMetadataRetriever()) {
        m.setDataSource(this, Uri.parse(uri));
        b = m.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, parte ? 320 : 640, parte ? 320 : 640);
      }
      return b == null ? "" : jpeg(b);
    } catch (Exception e) { return ""; }
  }

  private static String jpeg(Bitmap b) {
    ByteArrayOutputStream o = new ByteArrayOutputStream();
    b.compress(Bitmap.CompressFormat.JPEG, 78, o);
    return "data:image/jpeg;base64," + Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP);
  }

  private ArrayList<Uri> prontas(String id, int lote) {
    ArrayList<Uri> l = new ArrayList<>();
    JSONObject t = Dados.trabalho(this, id);
    JSONArray p = t == null ? null : t.optJSONArray("partes");
    for (int i = 0; p != null && i < p.length(); i++) {
      JSONObject o = p.optJSONObject(i);
      if (o.optInt("lote") == lote && "pronta".equals(o.optString("estado"))) l.add(Uri.parse(o.optString("uri")));
    }
    return l;
  }

  /** Chamado pela tela (index.html). */
  private final class Ponte {
    @JavascriptInterface public String estado() {
      try {
        return new JSONObject().put("cfg", Dados.cfg(MainActivity.this)).put("trabalhos", Dados.trabalhos(MainActivity.this)).put("corte", corte())
            .put("livre", Dados.livre()).put("versao", Atualizador.meuNome(MainActivity.this)).put("nova", Atualizador.pronta > 0 ? Atualizador.nome : "").toString();
      } catch (JSONException e) { return "{}"; }
    }
    @JavascriptInterface public void salvarCfg(String j) { Dados.sp(MainActivity.this).edit().putString("cfg", j).apply(); }
    @JavascriptInterface public void escolher(boolean galeria) {
      runOnUiThread(() -> {
        Intent i;
        if (galeria && Build.VERSION.SDK_INT >= 33) i = new Intent(MediaStore.ACTION_PICK_IMAGES).setType("video/*").putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, Math.min(30, MediaStore.getPickImagesMaxLimit()));
        else i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { aguardando = true; startActivityForResult(i, ESCOLHER); }
        catch (ActivityNotFoundException e) { aguardando = false; erro("Este celular não abriu o seletor de vídeos."); }
      });
    }
    /** j = {limite, pausa, fontes}: a mesma lista do plano, reordenada, reduzida ou aparada. */
    @JavascriptInterface public void replanejar(String j) {
      final int v = ++pedido;
      try {
        JSONObject o = new JSONObject(j);
        fila.execute(() -> planejar(o.optJSONArray("fontes"), o.optInt("limite", 58), o.optBoolean("pausa", true), v));
      } catch (JSONException e) { erro("Não consegui refazer o plano."); }
    }
    /** Quadro no instante pedido, para escolher onde aparar. */
    @JavascriptInterface public void quadro(String uri, int ms) {
      final int v = ++quadroPedido;
      minis.execute(() -> {
        if (v != quadroPedido) return;
        try (MediaMetadataRetriever m = new MediaMetadataRetriever()) {
          m.setDataSource(MainActivity.this, Uri.parse(uri));
          Bitmap b = m.getScaledFrameAtTime(ms * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, 640, 640);
          if (b != null) evento("quadro", new JSONObject().put("ms", ms).put("img", jpeg(b)));
        } catch (Exception ignored) {}
      });
    }
    /** id vazio = o vídeo recém-escolhido. Devolve o id do trabalho. */
    @JavascriptInterface public String cortar(String id, int lote) {
      if (CorteService.rodando != null) return CorteService.rodando;
      if (id.isEmpty()) {
        JSONObject a = atual;
        if (a == null) return "";
        Dados.incluir(MainActivity.this, a); id = a.optString("id"); atual = null;
      }
      final String fid = id;
      runOnUiThread(() -> {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
          requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
        try { CorteService.iniciar(MainActivity.this, fid, lote); }
        catch (RuntimeException e) { erro("O Android não deixou começar o corte agora. Tente de novo."); }
      });
      return fid;
    }
    @JavascriptInterface public void cancelar() { CorteService.cancelar = true; }
    @JavascriptInterface public void mini(String uri, boolean parte) {
      minis.execute(() -> { try { evento("mini", new JSONObject().put("uri", uri).put("img", MainActivity.this.mini(uri, parte))); } catch (JSONException ignored) {} });
    }
    @JavascriptInterface public void assistir(String uri) {
      runOnUiThread(() -> {
        aguardando = true;
        try { startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); }
        catch (RuntimeException e) { erro("Nenhum app do celular abriu este vídeo."); }
      });
    }
    @JavascriptInterface public void instagram() {
      runOnUiThread(() -> {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("instagram://story-camera")).setPackage("com.instagram.android")); }
        catch (RuntimeException e) {
          Intent i = getPackageManager().getLaunchIntentForPackage("com.instagram.android");
          if (i != null) startActivity(i); else erro("O Instagram não está instalado neste celular.");
        }
      });
    }
    @JavascriptInterface public void enviarLote(String id, int lote) {
      runOnUiThread(() -> {
        ArrayList<Uri> l = prontas(id, lote);
        if (l.isEmpty()) return;
        Intent i = new Intent(l.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE).setType("video/mp4")
            .setPackage("com.instagram.android").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        ClipData cd = ClipData.newRawUri("", l.get(0));
        for (int k = 1; k < l.size(); k++) cd.addItem(new ClipData.Item(l.get(k)));
        i.setClipData(cd);
        if (l.size() == 1) i.putExtra(Intent.EXTRA_STREAM, l.get(0)); else i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, l);
        aguardando = true;
        try { startActivity(i); } catch (RuntimeException e) { erro("O Instagram não aceitou o envio direto. Use \"Abrir Instagram\"."); }
      });
    }
    /** lote 0 = todos. Apaga só as partes que o app criou. */
    @JavascriptInterface public void apagar(String id, int lote) {
      if (id.equals(CorteService.rodando)) return;
      fila.execute(() -> {
        boolean[] falhou = {false};
        Dados.mudar(MainActivity.this, id, t -> {
          JSONArray p = t.getJSONArray("partes");
          for (int k = 0; k < p.length(); k++) {
            JSONObject o = p.getJSONObject(k);
            if (!"pronta".equals(o.optString("estado")) || (lote != 0 && o.getInt("lote") != lote)) continue;
            if (Dados.apagar(MainActivity.this, o.optString("uri"))) o.put("estado", "apagada"); else falhou[0] = true;
          }
        });
        if (falhou[0]) erro("Algumas partes não puderam ser apagadas. Apague pela galeria, no álbum Stories.");
        evento("estado", null);
      });
    }
    @JavascriptInterface public void esquecer(String id) {
      if (!id.equals(CorteService.rodando)) { Dados.remover(MainActivity.this, id); evento("estado", null); }
    }
    @JavascriptInterface public void procurarVersao() { rede.execute(() -> evento("versao", texto("r", Atualizador.procurar(MainActivity.this)))); }
    @JavascriptInterface public void atualizar() {
      if (CorteService.rodando != null) { erro("Espere o corte terminar para atualizar."); return; }
      runOnUiThread(() -> {
        if (!getPackageManager().canRequestPackageInstalls()) {
          erro("Ligue \"Permitir desta fonte\" para o Fatia Stories, volte e toque em Atualizar de novo.");
          startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
          return;
        }
        rede.execute(() -> { try { Atualizador.instalar(MainActivity.this); } catch (Exception e) { erro("Não consegui instalar a atualização. Tente de novo."); } });
      });
    }
  }
}
