package br.fatia.stories;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.SystemClock;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Corta em segundo plano, com aviso de progresso, mesmo com a tela apagada. */
public final class CorteService extends Service {
  static volatile String rodando;            // id do trabalho em andamento
  static volatile boolean cancelar;
  static volatile int feitas, total;
  static volatile double fracao;
  static volatile Runnable aoMudar;
  private static final String CANAL = "corte";
  private long ultimoAviso;

  /** lote 0 = todas as partes que faltam. */
  static void iniciar(Context c, String id, int lote) {
    if (rodando != null) return;
    rodando = id; cancelar = false; feitas = 0; total = 0; fracao = 0;
    try { c.startForegroundService(new Intent(c, CorteService.class).putExtra("id", id).putExtra("lote", lote)); }
    catch (RuntimeException e) { rodando = null; throw e; }
  }

  @Override public IBinder onBind(Intent i) { return null; }

  @Override public int onStartCommand(Intent in, int flags, int sid) {
    NotificationManager nm = getSystemService(NotificationManager.class);
    nm.createNotificationChannel(new NotificationChannel(CANAL, "Andamento do corte", NotificationManager.IMPORTANCE_LOW));
    startForeground(1, aviso("Preparando…", 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
    final String id = in == null ? null : in.getStringExtra("id");
    if (id == null) { rodando = null; stopSelf(); return START_NOT_STICKY; }
    final int lote = in.getIntExtra("lote", 0);
    new Thread(() -> {
      PowerManager.WakeLock wl = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "fatia:corte");
      wl.acquire(60 * 60 * 1000L);
      try { executar(this, id, lote, this::avisar); }
      finally {
        if (wl.isHeld()) wl.release();
        rodando = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        avisar();
      }
    }, "corte").start();
    return START_NOT_STICKY;
  }

  @Override public void onTimeout(int startId, int tipo) { cancelar = true; }

  private void avisar() {
    Runnable r = aoMudar; if (r != null) r.run();
    long t = SystemClock.elapsedRealtime();
    if (rodando != null && t - ultimoAviso > 700) {
      ultimoAviso = t;
      int pct = total == 0 ? 0 : (int) (100 * (feitas + fracao) / total);
      getSystemService(NotificationManager.class).notify(1, aviso("Parte " + Math.min(feitas + 1, total) + " de " + total, pct));
    }
  }

  private Notification aviso(String txt, int pct) {
    PendingIntent abrir = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
    return new Notification.Builder(this, CANAL).setSmallIcon(R.drawable.ic_corte).setContentTitle("Cortando para os Stories")
        .setContentText(txt).setProgress(100, pct, false).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(abrir).build();
  }

  static void executar(Context c, String id, int lote, Runnable andou) {
    List<Integer> novas = new ArrayList<>();
    try {
      JSONObject t = Dados.trabalho(c, id);
      if (t == null) return;
      JSONArray p = t.getJSONArray("partes");
      List<JSONObject> fila = new ArrayList<>();
      // Da última para a primeira: a Parte 1 fica como a mais recente da galeria.
      for (int i = p.length() - 1; i >= 0; i--) {
        JSONObject o = p.getJSONObject(i);
        if ("pendente".equals(o.optString("estado")) && (lote == 0 || o.getInt("lote") == lote)) fila.add(o);
      }
      total = fila.size();
      Dados.mudar(c, id, x -> x.remove("erro"));
      andou.run();
      JSONArray fontes = t.getJSONArray("fontes");
      long anterior = 0;
      for (JSONObject o : fila) {
        int n = o.getInt("n"); long ini = o.getLong("ini"), fim = o.getLong("fim");
        JSONObject fonte = fontes.getJSONObject(o.getInt("f"));
        double porUs = fonte.optLong("bytes") / (fonte.getLong("durMs") * 1000.0);
        if (Dados.livre() < (long) (porUs * (fim - ini) * 1.1) + (100L << 20))
          throw new Cortador.Falha("Acabou o espaço livre no celular. Libere espaço e toque em continuar.");
        // Uma parte por segundo no mínimo: a galeria ordena por data em segundos.
        long espera = 1100 - (SystemClock.elapsedRealtime() - anterior);
        if (anterior != 0 && espera > 0) SystemClock.sleep(espera);
        anterior = SystemClock.elapsedRealtime();
        final Uri atual = Dados.criarParte(c, n, p.length(), t.getLong("criado"));
        long[] visto = {0};
        int quadros;
        try (ParcelFileDescriptor d = c.getContentResolver().openFileDescriptor(atual, "rw")) {
          if (d == null) throw new IOException("Sem acesso ao arquivo da parte.");
          quadros = Cortador.copiar(c, Uri.parse(fonte.getString("uri")), ini, fim, o.getInt("modo"), d.getFileDescriptor(), f -> {
            if (cancelar) throw new Cortador.Cancelado();
            fracao = f;
            long ag = SystemClock.elapsedRealtime();
            if (ag - visto[0] > 150) { visto[0] = ag; andou.run(); }
          });
        }
        if (cancelar) throw new Cortador.Cancelado();
        long bytes;
        try (ParcelFileDescriptor d = c.getContentResolver().openFileDescriptor(atual, "r")) { bytes = d == null ? 0 : d.getStatSize(); }
        Dados.publicar(c, atual);
        final String u = atual.toString();
        Dados.mudar(c, id, x -> x.getJSONArray("partes").getJSONObject(n - 1)
            .put("estado", "pronta").put("uri", u).put("bytes", bytes).put("quadros", quadros));
        novas.add(n);
        fracao = 0; feitas++;
        andou.run();
      }
    } catch (Cortador.Cancelado e) {
      Dados.limparPendente(c);
      Dados.mudar(c, id, x -> {
        for (int n : novas) {
          JSONObject o = x.getJSONArray("partes").getJSONObject(n - 1);
          if (Dados.apagar(c, o.optString("uri"))) { o.put("estado", "pendente"); o.remove("uri"); }
        }
      });
    } catch (Exception e) {
      Dados.limparPendente(c);
      String m = e instanceof Cortador.Falha ? e.getMessage() : "O corte parou: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
      Dados.mudar(c, id, x -> x.put("erro", m));
    }
  }
}
