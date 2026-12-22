package br.fatia.stories;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** Divide o vídeo copiando as amostras já comprimidas. Nunca decodifica nem recomprime. */
final class Cortador {
  static final long MIN_FINAL_US = 3_000_000L;
  /** Folga ao buscar um quadro-chave, para o arredondamento do tempo não cair no anterior. */
  private static final long FOLGA_US = 1_000L;

  /** Como a parte termina: em quadro-chave, no fim do arquivo ou no ponto que a pessoa aparou. */
  static final int MEIO = 0, FINAL = 1, APARADO = 2;

  interface Andamento { void em(double fracao) throws Cancelado; }
  static final class Cancelado extends Exception {}
  /** Erro com mensagem pronta para mostrar na tela. */
  static final class Falha extends Exception { Falha(String m) { super(m); } }

  static final class Plano {
    String codec, corInfo; int largura, altura, rotacao; double fps, chaveSeg; long durUs; boolean temAudio; int naPausa;
    final List<long[]> partes = new ArrayList<>();
  }

  /** Um arquivo aberto + extrator parado em uma trilha. */
  private static final class Fonte implements AutoCloseable {
    final ParcelFileDescriptor pfd; final MediaExtractor ex = new MediaExtractor();
    int video = -1, audio = -1; boolean audioIncompativel;
    Fonte(Context c, Uri u) throws IOException, Falha {
      try { pfd = c.getContentResolver().openFileDescriptor(u, "r"); }
      catch (SecurityException | IOException e) { throw new Falha("Não consegui abrir o vídeo. Se ele está no Osmo ou no cartão, confira o cabo e escolha o vídeo de novo."); }
      if (pfd == null) throw new Falha("Não consegui abrir o vídeo.");
      try { ex.setDataSource(pfd.getFileDescriptor()); }
      catch (IOException | RuntimeException e) { fechar(); throw new Falha("Este arquivo não pôde ser lido como vídeo."); }
      for (int i = 0; i < ex.getTrackCount(); i++) {
        String m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
        if (m == null) continue;
        if (video < 0 && (m.equals("video/avc") || m.equals("video/hevc"))) video = i;
        else if (audio < 0 && m.startsWith("audio/")) {
          if (m.equals("audio/mp4a-latm")) audio = i; else audioIncompativel = true;
        }
      }
      if (video < 0) { fechar(); throw new Falha("Formato de vídeo não aceito. O app corta MP4 em H.264 ou HEVC, os formatos do Osmo."); }
      if (audio >= 0) audioIncompativel = false;
    }
    private void fechar() { ex.release(); try { pfd.close(); } catch (IOException ignored) {} }
    @Override public void close() { fechar(); }
  }

  private static int inteiro(MediaFormat f, String k, int p) {
    try { return f.containsKey(k) ? f.getInteger(k) : p; } catch (ClassCastException e) {
      try { return Math.round(f.getFloat(k)); } catch (RuntimeException e2) { return p; }
    }
  }

  static Plano planejar(Context c, Uri u, long limiteUs, long deUs, long ateUs, boolean pausas) throws IOException, Falha {
    try (Fonte f = new Fonte(c, u)) {
      if (f.audioIncompativel) throw new Falha("O som deste vídeo está num formato que não dá para copiar sem converter.");
      MediaFormat vf = f.ex.getTrackFormat(f.video);
      Plano p = new Plano();
      p.codec = "video/hevc".equals(vf.getString(MediaFormat.KEY_MIME)) ? "HEVC" : "H.264";
      p.rotacao = inteiro(vf, MediaFormat.KEY_ROTATION, 0);
      int w = inteiro(vf, MediaFormat.KEY_WIDTH, 0), h = inteiro(vf, MediaFormat.KEY_HEIGHT, 0);
      boolean gira = p.rotacao % 180 != 0;
      p.largura = gira ? h : w; p.altura = gira ? w : h;
      p.fps = inteiro(vf, MediaFormat.KEY_FRAME_RATE, 0);
      int transf = inteiro(vf, MediaFormat.KEY_COLOR_TRANSFER, 0);
      p.corInfo = transf == MediaFormat.COLOR_TRANSFER_HLG ? "HLG" : transf == MediaFormat.COLOR_TRANSFER_ST2084 ? "HDR10" : "normal";
      p.temAudio = f.audio >= 0;
      p.durUs = vf.containsKey(MediaFormat.KEY_DURATION) ? vf.getLong(MediaFormat.KEY_DURATION) : 0;
      if (p.durUs <= 0) throw new Falha("Não consegui descobrir a duração do vídeo.");
      f.ex.selectTrack(f.video);
      f.ex.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
      final long comeco = Math.max(0, f.ex.getSampleTime());
      long ini = comeco;
      p.chaveSeg = intervaloChaves(f.ex, ini);
      if (deUs > comeco) {
        f.ex.seekTo(deUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
        ini = Math.max(comeco, f.ex.getSampleTime());
      }
      final boolean aparado = ateUs > 0 && ateUs < p.durUs - 50_000;
      final long fimVideo = Math.max(aparado ? ateUs : p.durUs, ini + 1);
      if (aparado && fimVideo - ini < 1_000_000) throw new Falha("O trecho escolhido ficou curto demais. Deixe pelo menos 1 segundo.");
      Pausas ouvido = pausas && f.audio >= 0 ? new Pausas(c, u, f.audio) : null;
      try {
        while (fimVideo - ini > limiteUs) {
          long fim = chaveAntes(f.ex, ini, ini + limiteUs);
          if (ouvido != null) {
            long de = Math.max(ini + limiteUs * 6 / 10, ini + limiteUs - 12_000_000L);
            long q = ouvido.melhor(chavesEntre(f.ex, de, Math.min(ini + limiteUs, fimVideo - MIN_FINAL_US)), de, ini + limiteUs);
            if (q > ini) { fim = q; p.naPausa++; }
          }
          // Sobra final curta demais: esta parte cede um pedaço para a última.
          if (fimVideo - fim < MIN_FINAL_US) {
            long alt = chaveAntes(f.ex, ini, fimVideo - MIN_FINAL_US);
            if (alt > ini) fim = alt;
          }
          if (fim <= ini) throw new Falha("Este vídeo tem poucos pontos de corte (quadros-chave) para partes desse tamanho. Aumente a duração das partes.");
          p.partes.add(new long[]{ini, fim, MEIO});
          ini = fim;
        }
      } finally { if (ouvido != null) ouvido.close(); }
      p.partes.add(new long[]{ini, fimVideo, aparado ? APARADO : FINAL});
      return p;
    }
  }

  private static List<Long> chavesEntre(MediaExtractor ex, long de, long ate) {
    List<Long> l = new ArrayList<>();
    long t = de;
    while (l.size() < 200) {
      ex.seekTo(t, MediaExtractor.SEEK_TO_NEXT_SYNC);
      long s = ex.getSampleTime();
      if (s < t || s > ate) break;
      l.add(s); t = s + 2 * FOLGA_US;
    }
    return l;
  }

  /** Último quadro-chave em (ini, ate]; devolve ini se não houver. */
  private static long chaveAntes(MediaExtractor ex, long ini, long ate) {
    ex.seekTo(ate, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
    long t = ex.getSampleTime();
    return t > ini && t <= ate ? t : ini;
  }

  private static double intervaloChaves(MediaExtractor ex, long ini) {
    long t = ini; int n = 0;
    for (; n < 8; n++) {
      ex.seekTo(t + 2 * FOLGA_US, MediaExtractor.SEEK_TO_NEXT_SYNC);
      long s = ex.getSampleTime();
      if (s <= t) break;
      t = s;
    }
    return n == 0 ? 0 : (t - ini) / 1e6 / n;
  }

  /** Copia [ini, fim) para o destino. Devolve o número de quadros gravados. */
  static int copiar(Context c, Uri u, long ini, long fim, int modo, FileDescriptor destino, Andamento a)
      throws IOException, Falha, Cancelado {
    final boolean ultima = modo != MEIO;
    MediaMuxer mux = null; boolean iniciado = false, ok = false;
    try (Fonte v = new Fonte(c, u); Fonte s = v.audio >= 0 ? new Fonte(c, u) : null) {
      MediaFormat vf = v.ex.getTrackFormat(v.video);
      mux = new MediaMuxer(destino, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
      mux.setOrientationHint(inteiro(vf, MediaFormat.KEY_ROTATION, 0));
      int tv = mux.addTrack(vf), ta = -1;
      v.ex.selectTrack(v.video);
      v.ex.seekTo(ini + FOLGA_US, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
      if (Math.abs(v.ex.getSampleTime() - ini) > FOLGA_US) throw new Falha("O ponto de corte não foi encontrado. Escolha o vídeo de novo.");
      ini = v.ex.getSampleTime();
      if (s != null) {
        ta = mux.addTrack(s.ex.getTrackFormat(s.audio));
        s.ex.selectTrack(s.audio);
        s.ex.seekTo(ini, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        while (s.ex.getSampleTime() >= 0 && s.ex.getSampleTime() < ini) if (!s.ex.advance()) break;
      }
      mux.start(); iniciado = true;
      ByteBuffer[] buf = {ByteBuffer.allocateDirect(4 << 20)};
      MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
      int quadros = 0; long conta = 0, ultimo = 0;
      boolean fv = false, fa = s == null;
      while (!fv || !fa) {
        long pv = fv ? Long.MAX_VALUE : v.ex.getSampleTime();
        boolean acabou = !fv && v.ex.getSampleTrackIndex() < 0;
        // Se o cabo solta, o extrator só diz "acabou": conferir se chegou mesmo ao fim da parte.
        if (acabou && (!ultima || fim - ini - ultimo > 1_500_000)) throw new Falha("A leitura do vídeo parou no meio. Se ele está no Osmo ou no cartão, confira o cabo e toque em continuar.");
        if (!fv && (acabou || (modo == APARADO && quadros > 0 && pv >= fim)
            || (!ultima && quadros > 0 && (v.ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0 && pv >= fim - FOLGA_US))) {
          fv = true; continue;
        }
        long pa = fa ? Long.MAX_VALUE : s.ex.getSampleTime();
        if (!fa && (s.ex.getSampleTrackIndex() < 0 || (!ultima && pa >= fim) || (modo == FINAL && pa >= fim + 100_000) || (modo == APARADO && pa >= fim))) { fa = true; continue; }
        if (!fv && pv <= pa) {
          // Quadros que dependem do trecho anterior (raro, GOP aberto) não têm como abrir a parte.
          if (pv >= ini) { gravar(mux, tv, v.ex, buf, bi, pv - ini); quadros++; ultimo = Math.max(ultimo, pv - ini); }
          v.ex.advance();
        } else {
          gravar(mux, ta, s.ex, buf, bi, pa - ini);
          s.ex.advance();
        }
        if ((++conta & 31) == 0) a.em(Math.min(1, Math.max(0, (Math.min(pv, pa) - ini) / (double) (fim - ini))));
      }
      mux.stop(); iniciado = false; ok = true;
      return quadros;
    } catch (IllegalStateException | IllegalArgumentException e) {
      throw new Falha("Falha ao gravar a parte. Confira o espaço livre no celular" + (e.getMessage() == null ? "." : " (" + e.getMessage() + ")."));
    } finally {
      if (mux != null) {
        if (iniciado && !ok) try { mux.stop(); } catch (RuntimeException ignored) {}
        try { mux.release(); } catch (RuntimeException ignored) {}
      }
    }
  }

  private static void gravar(MediaMuxer mux, int trilha, MediaExtractor ex, ByteBuffer[] buf, MediaCodec.BufferInfo bi, long t) throws Falha {
    long tam = ex.getSampleSize();
    if (tam > buf[0].capacity()) buf[0] = ByteBuffer.allocateDirect((int) tam + (1 << 20));
    buf[0].clear();
    int n = ex.readSampleData(buf[0], 0);
    if (n < 0) throw new Falha("A leitura do vídeo foi interrompida. Se ele está no Osmo ou no cartão, confira o cabo.");
    int flags = (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0 ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
    bi.set(0, n, t, flags);
    mux.writeSampleData(trilha, buf[0], bi);
  }
  private Cortador() {}
}
