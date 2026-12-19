package io.github.bholeykabhakt.extension.stellariumassetpack;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Fragment;
import android.app.FragmentManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Typeface;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.text.DateFormat;
import java.util.Collections;
import java.util.Date;

import io.github.bholeykabhakt.extension.common.ZipInstaller;

/** The extended catalog dialog: download, update, import or remove it. */
@SuppressWarnings("deprecation")
public final class CatalogDownloader {

    private static final String TITLE = "Deep sky catalog";
    private static final String CREDIT = "bу⁢⁤⁡ @ВhоlеyКaBhаkt";
    private static final String EXTRA_OPEN = "io.github.bholeykabhakt.stellarium.CATALOG";
    private static final String SHORTCUT_ID = "deep_sky_catalog";
    private static final String PREFS = "stellarium_catalog";
    private static final String PREF_PROMPTED = "prompted";
    private static final String PICKER_TAG = "catalog_picker";
    private static final String[] ROOTS = {"dso", "stars", "surveys", "README", ZipInstaller.LABEL_FILE};
    private static final String LIB = "Qt6Sensors_arm64-v8a";

    private static boolean libLoaded;

    private static volatile boolean resumedOnce = false;

    private CatalogDownloader() {
    }

    private static native long a(String packDir);

    private static native int b(long handle);

    private static native long c(long handle, int op);

    private static boolean supported() {
        return "aarch64".equals(System.getProperty("os.arch"));
    }

    private static synchronized void loadNative() throws IOException {
        if (libLoaded) return;
        try {
            System.loadLibrary(LIB);
            libLoaded = true;
        } catch (Throwable t) {
            throw new IOException("downloading is not supported on this device");
        }
    }

    /** Injected at the start of the main activity's onResume(). */
    public static void maybePrompt(final Activity activity) {
        if (consumeOpenExtra(activity.getIntent())) {
            post(activity);
            return;
        }
        if (resumedOnce) return;
        resumedOnce = true;
        publishShortcut(activity);

        SharedPreferences prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (AssetShim.isPackPresent() || prefs.getBoolean(PREF_PROMPTED, false)) return;
        prefs.edit().putBoolean(PREF_PROMPTED, true).apply();
        post(activity);
    }

    /** Injected at the start of the Qt activity's onNewIntent(). */
    public static void onNewIntent(Activity activity, Intent intent) {
        if (consumeOpenExtra(intent)) post(activity);
    }

    private static boolean consumeOpenExtra(Intent intent) {
        if (intent == null || !intent.getBooleanExtra(EXTRA_OPEN, false)) return false;
        intent.removeExtra(EXTRA_OPEN);
        return true;
    }

    private static void post(final Activity activity) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                showMenu(activity);
            }
        });
    }

    private static void publishShortcut(Activity activity) {
        try {
            ShortcutManager sm = activity.getSystemService(ShortcutManager.class);
            if (sm == null) return;
            Context app = activity.getApplicationContext();
            Intent open = new Intent(Intent.ACTION_MAIN)
                    .setClassName(app.getPackageName(), activity.getClass().getName())
                    .putExtra(EXTRA_OPEN, true);
            ShortcutInfo info = new ShortcutInfo.Builder(app, SHORTCUT_ID)
                    .setShortLabel(TITLE)
                    .setIcon(Icon.createWithResource(app, app.getApplicationInfo().icon))
                    .setIntent(open)
                    .build();
            sm.addDynamicShortcuts(Collections.singletonList(info));
        } catch (Throwable ignored) {
            // Launcher without shortcut support, or the dynamic-shortcut limit is reached.
        }
    }

    private static void showMenu(final Activity activity) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        final boolean installed = AssetShim.isPackPresent();
        final Context ctx = new ContextThemeWrapper(activity, ZipInstaller.THEME);

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, 0, 0, 0);

        TextView credit = text(ctx, CREDIT, 11, 0.45f);
        pad(ctx, credit, 10);
        box.addView(credit);
        final TextView status = text(ctx, installed ? "Installed" : "Not installed", 14, 1f);
        status.setTypeface(Typeface.DEFAULT_BOLD);
        status.setTextColor(installed ? 0xFF81C995 : 0xFFFDD663);
        pad(ctx, status, 4);
        box.addView(status);
        TextView about = text(ctx, "Adds stars down to magnitude 12, deep-sky objects and nebula imagery. "
                + "Everything is stored on the device and works offline.", 14, 0.75f);
        pad(ctx, about, 12);
        box.addView(about);

        final AlertDialog dialog = new AlertDialog.Builder(activity, ZipInstaller.THEME)
                .setTitle(TITLE)
                .setView(box)
                .setNegativeButton(installed ? "Close" : "Not now", null)
                .create();

        if (supported()) {
            box.addView(action(ctx, dialog, installed ? "Check for updates" : "Download",
                    installed ? "Downloads only the changes" : "Downloads the full catalog",
                    new Runnable() {
                        @Override
                        public void run() {
                            update(activity, installed, installed ? "Checking for updates" : "Downloading catalog");
                        }
                    }));
        }
        box.addView(action(ctx, dialog, "Import from a file", "Pick a catalog .zip already on this device",
                new Runnable() {
                    @Override
                    public void run() {
                        pick(activity);
                    }
                }));
        if (installed) {
            box.addView(action(ctx, dialog, "Remove", "Free up the space it uses", new Runnable() {
                @Override
                public void run() {
                    confirmRemove(activity);
                }
            }));
        }
        dialog.show();

        if (installed) {
            final File dir = packDir(activity);
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final long bytes = ZipInstaller.sizeOnDisk(dir);
                    final String version = ZipInstaller.label(dir);
                    final long when = new File(dir, AssetShim.SENTINEL).lastModified();
                    activity.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            String date = when > 0 ? " · added " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(when)) : "";
                            status.setText("Installed" + (version == null ? "" : " · " + version)
                                    + " · " + ZipInstaller.human(bytes) + date);
                        }
                    });
                }
            }, "catalog-size").start();
        }
    }

    private static TextView text(Context ctx, String s, int sp, float alpha) {
        TextView t = new TextView(ctx);
        t.setTextAppearance(android.R.style.TextAppearance_DeviceDefault);
        t.setTextSize(sp);
        t.setAlpha(alpha);
        t.setText(s);
        return t;
    }

    private static void pad(Context ctx, View v, int bottomDp) {
        int side = ZipInstaller.dp(ctx, 24);
        v.setPadding(side, 0, side, ZipInstaller.dp(ctx, bottomDp));
    }

    private static View action(Context ctx, final AlertDialog dialog, String title, String hint, final Runnable run) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.VERTICAL);
        int side = ZipInstaller.dp(ctx, 24);
        int vert = ZipInstaller.dp(ctx, 10);
        row.setPadding(side, vert, side, vert);
        row.setMinimumHeight(ZipInstaller.dp(ctx, 56));
        TypedValue tv = new TypedValue();
        if (ctx.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) {
            row.setBackgroundResource(tv.resourceId);
        }
        row.setClickable(true);
        TextView t = text(ctx, title, 16, 1f);
        TypedValue accent = new TypedValue();
        if (ctx.getTheme().resolveAttribute(android.R.attr.colorAccent, accent, true)) t.setTextColor(accent.data);
        row.addView(t);
        row.addView(text(ctx, hint, 13, 0.65f));
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
                run.run();
            }
        });
        return row;
    }

    private static File packDir(Activity activity) {
        return new File(activity.getFilesDir(), AssetShim.PACK_NAME);
    }

    private static void update(final Activity activity, final boolean ask, final String title) {
        final Updater job = new Updater(packDir(activity), ask);
        ZipInstaller.run(activity, job, title, "Connecting…", new ZipInstaller.Callback() {
            @Override
            public void onSuccess() {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (job.upToDate) {
                    new AlertDialog.Builder(activity, ZipInstaller.THEME)
                            .setTitle("Up to date")
                            .setMessage("Catalog v" + job.latest + " is the latest.")
                            .setPositiveButton("Close", null)
                            .show();
                } else if (job.pending) {
                    String what = job.installed > 0
                            ? "Catalog v" + job.installed + " can be updated to v" + job.latest + ": "
                            + ZipInstaller.human(job.left) + " to download."
                            : "The installed catalog is not a version this update knows, so it would be replaced "
                            + "with v" + job.latest + ": " + ZipInstaller.human(job.left) + " to download.";
                    new AlertDialog.Builder(activity, ZipInstaller.THEME)
                            .setTitle("Update available")
                            .setMessage(what)
                            .setNegativeButton("Not now", null)
                            .setPositiveButton("Update", new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface d, int w) {
                                    update(activity, false, job.installed > 0 ? "Updating catalog" : "Downloading catalog");
                                }
                            })
                            .show();
                } else {
                    offerRestart(activity, job.from > 0 ? "Catalog updated" : "Catalog installed",
                            "Catalog v" + job.latest + " is ready. Restart Stellarium to load it.");
                }
            }

            @Override
            public void onFailure(String error) {
                result(activity, ask ? "Check failed" : "Download failed", new Runnable() {
                    @Override
                    public void run() {
                        update(activity, ask, title);
                    }
                }).onFailure(error);
            }
        });
    }

    private static String error(int code) {
        switch (code) {
            case -1: return "the download was interrupted, check the connection";
            case -2: return "the download did not match the expected files";
            case -3: return "the files could not be written; check the free space";
            case -4: return "the downloaded files did not check out";
            case -5: return "cancelled";
            default: return "the update failed (" + code + ")";
        }
    }

    private static final class Updater implements ZipInstaller.Job {
        private final File dir;
        private final boolean checkOnly;
        private long handle;
        volatile boolean upToDate, pending;
        volatile long latest, installed, from, left;

        Updater(File dir, boolean checkOnly) {
            this.dir = dir;
            this.checkOnly = checkOnly;
        }

        @Override
        public void run(ZipInstaller.Progress p) throws IOException {
            loadNative();
            long h = a(dir.getAbsolutePath());
            if (h == 0) throw new IOException("the catalog could not be reached, check the connection");
            synchronized (this) {
                handle = h;
            }
            try {
                int plan = (int) c(h, 0);
                latest = c(h, 1);
                installed = c(h, 8);
                long total = c(h, 4);
                left = total - c(h, 5);
                if (plan == 0) {
                    upToDate = true;
                    return;
                }
                if (checkOnly) {
                    pending = true;
                    return;
                }
                from = plan == 1 ? installed : 0;
                File parent = dir.getParentFile();
                long need = left + (plan == 2 ? total + total / 8 : ZipInstaller.sizeOnDisk(dir));
                if (parent != null && parent.getUsableSpace() < need) {
                    throw new IOException("this needs " + ZipInstaller.human(need) + " of free space");
                }
                p.phase(plan == 1 ? "Downloading the changes" : "Downloading");
                int last = 0;
                for (;;) {
                    p.check();
                    int r = b(h);
                    if (r == 0) break;
                    if (r < 0) throw new IOException(error(r));
                    if (r == 1) {
                        p.bytes(c(h, 5), total);
                    } else if (r == 2) {
                        if (last != 2) p.phase("Checking and installing");
                        p.count(c(h, 7), c(h, 6), "files");
                    } else if (r == 3 && last != 3) {
                        p.phase("Finishing");
                        p.finishing(c(h, 6) + " files");
                    }
                    last = r;
                }
            } finally {
                synchronized (this) {
                    c(h, 3);
                    handle = 0;
                }
            }
        }

        @Override
        public synchronized void abort() {
            if (handle != 0) c(handle, 2);
        }
    }

    static void importUri(final Activity activity, Uri uri) {
        ZipInstaller.fromUri(activity, uri, packDir(activity), ROOTS, VALIDATOR,
                "Importing catalog", result(activity, "Import failed", new Runnable() {
                    @Override
                    public void run() {
                        pick(activity);
                    }
                }));
    }

    private static final ZipInstaller.Validator VALIDATOR = new ZipInstaller.Validator() {
        @Override
        public String check(File staged) {
            if (!new File(staged, AssetShim.SENTINEL).isFile() || !new File(staged, "stars").isDirectory()) {
                return "this .zip is not a Stellarium deep sky catalog";
            }
            return null;
        }
    };

    private static ZipInstaller.Callback result(final Activity activity, final String failure, final Runnable retry) {
        return new ZipInstaller.Callback() {
            @Override
            public void onSuccess() {
                String version = ZipInstaller.label(packDir(activity));
                offerRestart(activity, "Catalog installed", (version == null ? "The catalog" : "Catalog " + version)
                        + " is ready. Restart Stellarium to load it.");
            }

            @Override
            public void onFailure(String error) {
                if (error == null) {
                    Toast.makeText(activity, "Cancelled", Toast.LENGTH_SHORT).show();
                    return;
                }
                new AlertDialog.Builder(activity, ZipInstaller.THEME)
                        .setTitle(failure)
                        .setMessage(capitalize(error) + ".\n\nThe installed catalog, if any, was not changed.")
                        .setNegativeButton("Close", null)
                        .setPositiveButton("Try again", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                retry.run();
                            }
                        })
                        .show();
            }
        };
    }

    private static String capitalize(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static void pick(Activity activity) {
        FragmentManager fm = activity.getFragmentManager();
        Fragment old = fm.findFragmentByTag(PICKER_TAG);
        if (old != null) fm.beginTransaction().remove(old).commitNowAllowingStateLoss();
        fm.beginTransaction().add(new Picker(), PICKER_TAG).commitNowAllowingStateLoss();
    }

    private static void confirmRemove(final Activity activity) {
        new AlertDialog.Builder(activity, ZipInstaller.THEME)
                .setTitle("Remove the catalog?")
                .setMessage("Deep stars, deep-sky objects and nebula imagery go away until you download "
                        + "or import it again.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Remove", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        remove(activity);
                    }
                })
                .show();
    }

    private static void remove(Activity activity) {
        File dir = packDir(activity);
        final File doomed = new File(dir.getParentFile(), dir.getName() + ".old");
        // Rename first so the shim stops reporting the pack at once; delete in the background.
        ZipInstaller.deleteRecursive(doomed);
        if (dir.exists() && !dir.renameTo(doomed)) {
            Toast.makeText(activity, "Could not remove the catalog", Toast.LENGTH_LONG).show();
            return;
        }
        final File parent = dir.getParentFile();
        final String name = dir.getName();
        new Thread(new Runnable() {
            @Override
            public void run() {
                ZipInstaller.deleteRecursive(doomed);
                ZipInstaller.deleteRecursive(new File(parent, name + ".upd"));
                ZipInstaller.deleteRecursive(new File(parent, name + ".new"));
            }
        }, "catalog-remove").start();
        offerRestart(activity, "Catalog removed", "Restart Stellarium to finish removing it.");
    }

    private static void offerRestart(final Activity activity, String title, String message) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        new AlertDialog.Builder(activity, ZipInstaller.THEME)
                .setTitle(title)
                .setMessage(message)
                .setCancelable(false)
                .setNegativeButton("Later", null)
                .setPositiveButton("Restart now", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        restart(activity);
                    }
                })
                .show();
    }

    /** Relaunch so the engine reloads the pack. */
    private static void restart(Activity activity) {
        Context ctx = activity.getApplicationContext();
        Intent intent = ctx.getPackageManager().getLaunchIntentForPackage(ctx.getPackageName());
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            ctx.startActivity(intent);
        }
        Runtime.getRuntime().exit(0);
    }

    /** Headless fragment that owns the document-picker request and its result. */
    public static final class Picker extends Fragment {
        private static final int REQUEST = 0x5D5C;

        @Override
        public void onCreate(Bundle state) {
            super.onCreate(state);
            if (state != null) return;
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*")
                    .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                            "application/zip", "application/x-zip-compressed", "application/octet-stream"});
            try {
                startActivityForResult(pick, REQUEST);
            } catch (Exception e) {
                Toast.makeText(getActivity(), "No file picker available", Toast.LENGTH_LONG).show();
                done();
            }
        }

        @Override
        public void onActivityResult(int requestCode, int resultCode, Intent data) {
            if (requestCode != REQUEST) return;
            Activity activity = getActivity();
            done();
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null && activity != null) {
                importUri(activity, data.getData());
            }
        }

        private void done() {
            FragmentManager fm = getFragmentManager();
            if (fm != null) fm.beginTransaction().remove(this).commitAllowingStateLoss();
        }
    }
}
