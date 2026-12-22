package br.fatia.stories;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import org.json.JSONObject;

/** Procura versão nova no GitHub, baixa e entrega ao instalador do Android. */
final class Atualizador {
  static final String BASE = "https://github.com/danielsoaresbarboza-debug/fatia-stories/releases/download/apk/";
  /** Versão baixada e conferida, pronta para instalar (0 = nenhuma). */
  static volatile int pronta; static volatile String nome = "";
  private static volatile boolean ocupado;

  static File arquivo(Context c) { return new File(c.getCacheDir(), "novo.apk"); }

  static int minha(Context c) {
    try { return (int) c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode(); }
    catch (PackageManager.NameNotFoundException e) { return 0; }
  }
  static String meuNome(Context c) {
    try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; }
    catch (PackageManager.NameNotFoundException e) { return ""; }
  }

  /** Roda fora da thread principal. Devolve "nova", "igual", "ocupado" ou "erro". */
  static String procurar(Context c) {
    if (ocupado) return "ocupado";
    ocupado = true;
    try {
      JSONObject v = new JSONObject(new String(ler(BASE + "versao.json"), "UTF-8"));
      int cod = v.getInt("versionCode");
      if (cod <= minha(c)) { arquivo(c).delete(); return "igual"; }
      if (pronta == cod && arquivo(c).exists()) return "nova";
      File f = arquivo(c);
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      HttpURLConnection h = abrir(BASE + "FatiaStories.apk");
      try (InputStream in = h.getInputStream(); OutputStream out = new FileOutputStream(f)) {
        byte[] b = new byte[65536]; int n;
        while ((n = in.read(b)) > 0) { out.write(b, 0, n); md.update(b, 0, n); }
      } finally { h.disconnect(); }
      StringBuilder hex = new StringBuilder();
      for (byte x : md.digest()) hex.append(String.format("%02x", x));
      if (!hex.toString().equalsIgnoreCase(v.getString("sha256"))) { f.delete(); return "erro"; }
      nome = v.optString("versionName"); pronta = cod;
      return "nova";
    } catch (Exception e) { return "erro"; }
    finally { ocupado = false; }
  }

  private static HttpURLConnection abrir(String u) throws IOException {
    HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection();
    h.setConnectTimeout(15000); h.setReadTimeout(30000); h.setUseCaches(false);
    if (h.getResponseCode() != 200) { h.disconnect(); throw new IOException("HTTP"); }
    return h;
  }
  private static byte[] ler(String u) throws IOException {
    HttpURLConnection h = abrir(u);
    try (InputStream in = h.getInputStream()) {
      ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[8192]; int n;
      while ((n = in.read(b)) > 0) o.write(b, 0, n);
      return o.toByteArray();
    } finally { h.disconnect(); }
  }

  /** O Android só deixa atualizar sem perguntar quando foi o próprio app que se instalou da última vez. */
  static boolean semPerguntar(Context c) {
    if (Build.VERSION.SDK_INT < 31 || !c.getPackageManager().canRequestPackageInstalls()) return false;
    try { return c.getPackageName().equals(c.getPackageManager().getInstallSourceInfo(c.getPackageName()).getInstallingPackageName()); }
    catch (PackageManager.NameNotFoundException e) { return false; }
  }

  static void instalar(Context c) throws IOException {
    File f = arquivo(c);
    PackageInstaller pi = c.getPackageManager().getPackageInstaller();
    PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
    sp.setAppPackageName(c.getPackageName());
    sp.setSize(f.length());
    if (Build.VERSION.SDK_INT >= 31) sp.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
    int id = pi.createSession(sp);
    try (PackageInstaller.Session s = pi.openSession(id)) {
      try (InputStream in = new FileInputStream(f); OutputStream out = s.openWrite("base.apk", 0, f.length())) {
        byte[] b = new byte[65536]; int n;
        while ((n = in.read(b)) > 0) out.write(b, 0, n);
        s.fsync(out);
      }
      int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
      s.commit(PendingIntent.getBroadcast(c, id, new Intent(c, InstalarReceiver.class), fl).getIntentSender());
    }
  }
  private Atualizador() {}
}
