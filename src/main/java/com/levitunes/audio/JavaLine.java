package com.levitunes.audio;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Control;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.FloatControl;
import javax.sound.sampled.SourceDataLine;

/** Java Sound output (not available in every launcher). */
final class JavaLine implements PcmLine {
    private static final AudioFormat FORMAT =
            new AudioFormat(AudioEngine.OUT_RATE, 16, AudioEngine.OUT_CHANNELS, true, false);
    private final SourceDataLine line;

    JavaLine() throws Exception {
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, FORMAT);
        line = (SourceDataLine) AudioSystem.getLine(info);
        line.open(FORMAT, AudioEngine.OUT_RATE * AudioEngine.OUT_FRAME_BYTES / 5);   // ~200 ms
    }

    @Override public void write(byte[] data, int off, int len) { line.write(data, off, len); }
    @Override public void start() { line.start(); }
    @Override public void stop() { line.stop(); }
    @Override public void flush() { line.flush(); }
    @Override public void drain() { line.drain(); }
    @Override public void close() {
        try { line.stop(); } catch (Throwable ignored) { }
        try { line.close(); } catch (Throwable ignored) { }
    }
    @Override public long framePosition() { return line.getLongFramePosition(); }
    @Override public String name() { return "Java Sound"; }

    @Override public void setGain(int percent) {
        float pct = percent / 100f;
        try {
            Control c = line.getControl(FloatControl.Type.MASTER_GAIN);
            if (c instanceof FloatControl gain) {
                float min = gain.getMinimum(), max = gain.getMaximum();
                float db = percent <= 0 ? min : (float) (20.0 * Math.log10(pct));
                gain.setValue(Math.max(min, Math.min(max, db)));
                return;
            }
        } catch (Throwable ignored) { }
        try {
            Control c = line.getControl(FloatControl.Type.VOLUME);
            if (c instanceof FloatControl vol) {
                vol.setValue(Math.max(vol.getMinimum(), Math.min(vol.getMaximum(), pct)));
            }
        } catch (Throwable ignored) { }
    }
}
