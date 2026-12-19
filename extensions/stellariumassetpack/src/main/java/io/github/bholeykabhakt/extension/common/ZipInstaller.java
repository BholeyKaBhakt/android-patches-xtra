package io.github.bholeykabhakt.extension.common;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Streams a .zip into a staging dir behind a progress dialog, then swaps it into place. */
public final class ZipInstaller {

    public interface Callback {
        void onSuccess();

        /** {@code error} is null when the user cancelled. */
        void onFailure(String error);
    }

    /** A download opened at run time, on the worker thread. */
    public interface Source {
        Stream open() throws IOException;
    }

    public abstract static class Stream extends InputStream {
        public abstract long size();

        public abstract String label();

        public abstract void abort();
    }

    /** Work that is not an archive, run behind the same dialog. */
    public interface Job {
        void run(Progress p) throws IOException;

        void abort();
    }

    public interface Progress {
        void phase(String text);

        void bytes(long done, long total);

        void count(long done, long total, String unit);

        void finishing(String detail);

        void check() throws IOException;
    }

    /** Checks the staged tree before it replaces the current one; return an error or null. */
    public interface Validator {
        String check(File staged);
    }

    /** Optional one-line label at the archive root (e.g. the pack version). */
    public static final String LABEL_FILE = "VERSION";

    public static final int THEME = android.R.style.Theme_DeviceDefault_Dialog_Alert;

    private static final String WORKER = "QtThread";

    private static final class Cancelled extends IOException {
    }

    private ZipInstaller() {
    }

    public static void fromSource(Activity activity, Source source, File dest, String[] roots,
                                  Validator validator, String title, Callback cb) {
        start(activity, null, source, dest, roots, validator, title, cb);
    }

    public static void fromUri(Activity activity, Uri uri, File dest, String[] roots,
                               Validator validator, String title, Callback cb) {
        start(activity, uri, null, dest, roots, validator, title, cb);
    }

    public static void run(final Activity activity, final Job job, String title, String firstPhase, final Callback cb) {
        final Ui ui = new Ui(activity, title, firstPhase);
        ui.job = job;
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    job.run(new JobProgress(ui));
                    ui.check();
                    finish(activity, ui, cb, null, false);
                } catch (Exception e) {
                    boolean cancelled = e instanceof Cancelled || ui.cancelled;
                    String msg = e.getMessage();
                    finish(activity, ui, cb, msg == null ? e.getClass().getSimpleName() : msg, cancelled);
                }
            }
        }, WORKER).start();
    }

    private static void start(final Activity activity, final Uri uri, final Source source,
                              final File dest, final String[] roots, final Validator validator,
                              final String title, final Callback cb) {
        final Ui ui = new Ui(activity, title, uri == null ? "Connecting…" : "Opening file…");
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        new Thread(new Runnable() {
            @Override
            public void run() {
                File stage = new File(dest.getParentFile(), dest.getName() + ".tmp");
                File old = new File(dest.getParentFile(), dest.getName() + ".old");
                Stream opened = null;
                try {
                    deleteRecursive(stage);
                    deleteRecursive(old);
                    InputStream raw;
                    long total;
                    String label = null;
                    if (source != null) {
                        opened = source.open();
                        ui.stream = opened;
                        ui.check();
                        raw = opened;
                        total = opened.size();
                        label = opened.label();
                    } else {
                        raw = activity.getContentResolver().openInputStream(uri);
                        if (raw == null) throw new IOException("cannot open the file");
                        total = sizeOf(activity, uri);
                    }
                    ui.base = uri == null ? "Downloading and unpacking" : "Unpacking";
                    ui.phase(ui.base);
                    InputStream in = new Counting(new BufferedInputStream(raw, 1 << 16), total, ui);
                    try {
                        extract(in, stage, roots, ui);
                        drain(in);
                    } finally {
                        in.close();
                    }
                    ui.phase("Checking files");
                    ui.finishing(ui.files + " files");
                    if (label != null && !new File(stage, LABEL_FILE).exists()) writeLabel(stage, label);
                    String bad = validator == null ? null : validator.check(stage);
                    if (bad != null) throw new IOException(bad);
                    ui.check();

                    if (dest.exists() && !dest.renameTo(old)) throw new IOException("cannot replace the current files");
                    if (!stage.renameTo(dest)) {
                        old.renameTo(dest);
                        throw new IOException("cannot move the files into place");
                    }
                    deleteRecursive(old);
                    finish(activity, ui, cb, null, false);
                } catch (Exception e) {
                    deleteRecursive(stage);
                    boolean cancelled = e instanceof Cancelled || ui.cancelled;
                    String msg = e.getMessage();
                    finish(activity, ui, cb, msg == null ? e.getClass().getSimpleName() : msg, cancelled);
                } finally {
                    if (opened != null) {
                        try {
                            opened.close();
                        } catch (IOException ignored) {
                            // already closed with the extractor's stream
                        }
                    }
                }
            }
        }, WORKER).start();
    }

    private static void extract(InputStream in, File stage, String[] roots, Ui ui) throws IOException {
        if (!stage.mkdirs()) throw new IOException("cannot create " + stage.getName());
        String canon = stage.getCanonicalPath() + File.separator;
        ZipInputStream zin = new ZipInputStream(in);
        byte[] buf = new byte[1 << 16];
        String prefix = null;
        int files = 0;
        ZipEntry e;
        while ((e = zin.getNextEntry()) != null) {
            String name = e.getName().replace('\\', '/');
            if (prefix == null) prefix = prefixOf(name, roots);
            if (prefix == null || !name.startsWith(prefix) || name.length() == prefix.length()) continue;
            String rel = name.substring(prefix.length());
            File out = new File(stage, rel);
            if (!out.getCanonicalPath().startsWith(canon)) throw new IOException("bad entry " + name);
            if (e.isDirectory()) {
                out.mkdirs();
                continue;
            }
            File parent = out.getParentFile();
            if (parent != null) parent.mkdirs();
            OutputStream fo = new FileOutputStream(out);
            try {
                int n;
                while ((n = zin.read(buf)) != -1) fo.write(buf, 0, n);
            } finally {
                fo.close();
            }
            ui.files = ++files;
            if (rel.equals(LABEL_FILE)) {
                String v = label(stage);
                if (v != null) ui.phase(ui.base + " · " + v);
            }
        }
        if (files == 0) throw new IOException("not a catalog archive");
    }

    private static String prefixOf(String name, String[] roots) {
        String[] parts = name.split("/");
        StringBuilder prefix = new StringBuilder();
        for (String part : parts) {
            for (String root : roots) if (part.equals(root)) return prefix.toString();
            prefix.append(part).append('/');
        }
        return null;
    }

    private static void writeLabel(File dir, String label) throws IOException {
        OutputStream o = new FileOutputStream(new File(dir, LABEL_FILE));
        try {
            o.write((label + "\n").getBytes("UTF-8"));
        } finally {
            o.close();
        }
    }

    private static void drain(InputStream in) throws IOException {
        byte[] buf = new byte[1 << 16];
        while (in.read(buf) != -1) {
            // consume
        }
    }

    private static long sizeOf(Activity activity, Uri uri) {
        try (Cursor c = activity.getContentResolver().query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (Exception ignored) {
        }
        return -1;
    }

    public static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        f.delete();
    }

    public static String label(File dir) {
        File f = new File(dir, LABEL_FILE);
        if (!f.isFile() || f.length() > 4096) return null;
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f))) {
            String line = r.readLine();
            return line == null || line.trim().isEmpty() ? null : line.trim();
        } catch (IOException e) {
            return null;
        }
    }

    public static long sizeOnDisk(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        long sum = 0;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) sum += sizeOnDisk(k);
        return sum;
    }

    public static String human(long bytes) {
        if (bytes < 0) return "?";
        double mb = bytes / 1_000_000.0;
        if (mb >= 1000.0) return String.format(Locale.US, "%.2f GB", mb / 1000.0);
        if (mb >= 100.0) return String.format(Locale.US, "%.0f MB", mb);
        return String.format(Locale.US, "%.1f MB", mb);
    }

    private static String eta(long seconds) {
        if (seconds < 60) return "under a minute left";
        long min = (seconds + 30) / 60;
        if (min < 60) return min + " min left";
        return String.format(Locale.US, "%d h %02d min left", min / 60, min % 60);
    }

    public static int dp(Context ctx, int dp) {
        return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
    }

    private static void finish(final Activity activity, final Ui ui, final Callback cb, final String err,
                               final boolean cancelled) {
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                ui.dismiss();
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (cancelled) cb.onFailure(null);
                else if (err == null) cb.onSuccess();
                else cb.onFailure(err);
            }
        });
    }

    /** Progress dialog: phase line, bar, "x of y · speed · eta" line and a Cancel button. */
    private static final class Ui {
        final Activity activity;
        final AlertDialog dialog;
        final TextView phase;
        final ProgressBar bar;
        final TextView detail;
        volatile boolean cancelled;
        volatile Stream stream;
        volatile Job job;
        volatile int files;
        volatile String base = "";

        Ui(Activity activity, String title, String firstPhase) {
            this.activity = activity;
            Context ctx = new android.view.ContextThemeWrapper(activity, THEME);
            LinearLayout box = new LinearLayout(ctx);
            box.setOrientation(LinearLayout.VERTICAL);
            int pad = dp(ctx, 24);
            box.setPadding(pad, dp(ctx, 8), pad, dp(ctx, 4));

            phase = new TextView(ctx);
            phase.setTextAppearance(android.R.style.TextAppearance_DeviceDefault_Medium);
            phase.setTextSize(15);
            phase.setText(firstPhase);
            box.addView(phase);

            bar = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
            bar.setIndeterminate(true);
            bar.setMax(1000);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(ctx, 12);
            lp.bottomMargin = dp(ctx, 6);
            box.addView(bar, lp);

            detail = new TextView(ctx);
            detail.setTextAppearance(android.R.style.TextAppearance_DeviceDefault_Small);
            detail.setAlpha(0.7f);
            detail.setText("Keep the app open until this finishes.");
            box.addView(detail);

            dialog = new AlertDialog.Builder(activity, THEME)
                    .setTitle(title)
                    .setView(box)
                    .setCancelable(false)
                    .setNegativeButton("Cancel", null)
                    .create();
            dialog.show();
            final Button cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
            cancel.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    cancelled = true;
                    cancel.setEnabled(false);
                    cancel.setText("Cancelling…");
                    final Stream st = stream;
                    final Job jb = job;
                    if (st != null || jb != null) {
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                if (st != null) st.abort();
                                if (jb != null) jb.abort();
                            }
                        }, "zip-cancel").start();
                    }
                }
            });
        }

        void check() throws Cancelled {
            if (cancelled) throw new Cancelled();
        }

        void phase(final String text) {
            ui(new Runnable() {
                @Override
                public void run() {
                    phase.setText(text);
                }
            });
        }

        void finishing(final String text) {
            ui(new Runnable() {
                @Override
                public void run() {
                    bar.setIndeterminate(true);
                    detail.setText(text);
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setVisibility(View.GONE);
                }
            });
        }

        void progress(final long done, final long total, final double bytesPerSec) {
            ui(new Runnable() {
                @Override
                public void run() {
                    StringBuilder s = new StringBuilder();
                    if (total > 0) {
                        bar.setIndeterminate(false);
                        bar.setProgress((int) Math.min(1000, done * 1000 / total));
                        s.append(human(done)).append(" of ").append(human(total));
                    } else {
                        s.append(human(done));
                    }
                    if (bytesPerSec > 0) {
                        s.append(" · ").append(human((long) bytesPerSec)).append("/s");
                        if (total > done) s.append(" · ").append(eta((long) ((total - done) / bytesPerSec)));
                    }
                    detail.setText(s);
                }
            });
        }

        void counted(final long done, final long total, final String unit) {
            ui(new Runnable() {
                @Override
                public void run() {
                    if (total > 0) {
                        bar.setIndeterminate(false);
                        bar.setProgress((int) Math.min(1000, done * 1000 / total));
                    }
                    detail.setText(done + " of " + total + " " + unit);
                }
            });
        }

        void dismiss() {
            try {
                dialog.dismiss();
            } catch (Throwable ignored) {
                // window already gone
            }
        }

        private void ui(Runnable r) {
            if (!cancelled) activity.runOnUiThread(r);
        }
    }

    private static final class JobProgress implements Progress {
        private final Ui ui;
        private long lastTick, windowStart, windowBytes, lastBytes = -1, started;
        private double rate;

        JobProgress(Ui ui) {
            this.ui = ui;
        }

        @Override
        public void phase(String text) {
            lastTick = 0;
            ui.phase(text);
        }

        @Override
        public void bytes(long done, long total) {
            long now = SystemClock.elapsedRealtime();
            if (lastBytes < 0) {
                started = windowStart = now;
                lastBytes = done;
            }
            windowBytes += done - lastBytes;
            lastBytes = done;
            if (now - lastTick < Counting.TICK_MS) return;
            lastTick = now;
            long span = now - windowStart;
            if (span >= 2000) {
                double r = windowBytes * 1000.0 / span;
                rate = rate == 0 ? r : rate * 0.6 + r * 0.4;
                windowStart = now;
                windowBytes = 0;
            }
            ui.progress(done, total, now - started >= 2000 ? rate : 0);
        }

        @Override
        public void count(long done, long total, String unit) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastTick < Counting.TICK_MS && done < total) return;
            lastTick = now;
            ui.counted(done, total, unit);
        }

        @Override
        public void finishing(String detail) {
            ui.finishing(detail);
        }

        @Override
        public void check() throws IOException {
            ui.check();
        }
    }

    private static final class Counting extends FilterInputStream {
        private static final long TICK_MS = 300;
        private final long total;
        private final Ui ui;
        private final long started = SystemClock.elapsedRealtime();
        private long done;
        private long lastTick;
        private long windowStart = started;
        private long windowBytes;
        private double rate;

        Counting(InputStream in, long total, Ui ui) {
            super(in);
            this.total = total;
            this.ui = ui;
            ui.progress(0, total, 0);
        }

        @Override
        public int read() throws IOException {
            ui.check();
            int b = super.read();
            if (b >= 0) count(1);
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            ui.check();
            int n = super.read(b, off, len);
            if (n > 0) count(n);
            return n;
        }

        private void count(int n) {
            done += n;
            windowBytes += n;
            long now = SystemClock.elapsedRealtime();
            if (now - lastTick < TICK_MS) return;
            lastTick = now;
            long span = now - windowStart;
            if (span >= 2000) {
                double r = windowBytes * 1000.0 / span;
                rate = rate == 0 ? r : rate * 0.6 + r * 0.4;
                windowStart = now;
                windowBytes = 0;
            }
            ui.progress(done, total, now - started >= 2000 ? rate : 0);
        }
    }
}
