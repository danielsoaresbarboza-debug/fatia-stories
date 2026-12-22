package br.fatia.stories;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.List;

/** Escuta um trecho do som só para achar onde a pessoa faz pausa. Nada do que é decodificado aqui vai para as partes. */
final class Pausas implements AutoCloseable {
  private static final int PASSO_US = 20_000;
  private final ParcelFileDescriptor pfd; private final MediaExtractor ex = new MediaExtractor(); private final int trilha;

  Pausas(Context c, Uri u, int trilha) throws java.io.IOException {
    this.trilha = trilha;
    pfd = c.getContentResolver().openFileDescriptor(u, "r");
    if (pfd == null) throw new java.io.IOException("Sem acesso ao som.");
    ex.setDataSource(pfd.getFileDescriptor());
    ex.selectTrack(trilha);
  }
  @Override public void close() { ex.release(); try { pfd.close(); } catch (java.io.IOException ignored) {} }

  /** O melhor quadro-chave dentro de uma pausa, ou -1. Qualquer problema no som vira -1: o corte segue pelo tempo. */
  long melhor(List<Long> chaves, long de, long ate) {
    if (chaves.isEmpty() || ate - de < 1_000_000) return -1;
    try { return escolher(volumes(de, ate), chaves, de, ate); } catch (Exception e) { return -1; }
  }

  static long escolher(float[] db, List<Long> chaves, long de, long ate) {
    float[] o = db.clone(); Arrays.sort(o);
    float fundo = o[o.length / 10], fala = o[o.length * 9 / 10];
    if (fala - fundo < 9) return -1;                       // som constante: não dá para separar fala de pausa
    float lim = fundo + (fala - fundo) * .35f;
    long melhor = -1; double nota = 0;
    for (long k : chaves) {
      int i = (int) ((k - de) / PASSO_US);
      if (i < 2 || i > db.length - 3) continue;
      int a = i, b = i;
      while (a >= 0 && db[a] < lim) a--;
      while (b < db.length && db[b] < lim) b++;
      // Pausa de pelo menos 0,2 s, com folga de 0,04 s para cada lado do corte.
      if (b - a - 1 < 200_000 / PASSO_US || i - a < 3 || b - i < 3) continue;
      double n = Math.min((b - a - 1) * PASSO_US / 1e6, .8) + .4 * (k - de) / (ate - de);
      if (n > nota) { nota = n; melhor = k; }
    }
    return melhor;
  }

  /** Volume em dB a cada 20 ms. */
  private float[] volumes(long de, long ate) throws Exception {
    int n = (int) ((ate - de) / PASSO_US) + 1;
    double[] soma = new double[n]; long[] qt = new long[n];
    MediaFormat f = ex.getTrackFormat(trilha);
    MediaCodec d = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME));
    try {
      d.configure(f, null, null, 0); d.start();
      ex.seekTo(Math.max(0, de - 100_000), MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
      MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
      int hz = f.getInteger(MediaFormat.KEY_SAMPLE_RATE), ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
      boolean fimIn = false, fimOut = false; int parado = 0;
      while (!fimOut && parado < 400) {
        if (!fimIn) {
          int i = d.dequeueInputBuffer(5000);
          if (i >= 0) {
            long t = ex.getSampleTime(); int k = t > ate ? -1 : ex.readSampleData(d.getInputBuffer(i), 0);
            if (k < 0) { d.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fimIn = true; }
            else { d.queueInputBuffer(i, 0, k, Math.max(0, t), 0); ex.advance(); }
          }
        }
        int o = d.dequeueOutputBuffer(bi, 5000);
        if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
          MediaFormat m = d.getOutputFormat();
          hz = m.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = m.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
          if (m.containsKey(MediaFormat.KEY_PCM_ENCODING) && m.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT) throw new IllegalStateException();
        } else if (o >= 0) {
          parado = 0;
          ByteBuffer b = d.getOutputBuffer(o); b.position(bi.offset).limit(bi.offset + bi.size);
          ShortBuffer s = b.order(ByteOrder.nativeOrder()).asShortBuffer();
          for (int q = 0, total = s.remaining() / ch; q < total; q++) {
            int x = (int) Math.floorDiv(bi.presentationTimeUs + q * 1_000_000L / hz - de, (long) PASSO_US);
            double v = s.get(q * ch);
            if (x >= 0 && x < n) { soma[x] += v * v; qt[x]++; }
          }
          d.releaseOutputBuffer(o, false);
          fimOut = (bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
        } else parado++;
      }
    } finally { d.release(); }
    int uteis = n; while (uteis > 0 && qt[uteis - 1] == 0) uteis--;
    if (uteis < 20) throw new IllegalStateException();
    float[] r = new float[uteis];
    for (int i = 0; i < uteis; i++) r[i] = (float) (10 * Math.log10((qt[i] == 0 ? 0 : soma[i] / qt[i]) + 1));
    return r;
  }
}
