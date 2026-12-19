package io.github.bholeykabhakt.extension.stellariumassetpack;

import android.content.Context;

import com.google.android.play.core.assetpacks.AssetPackLocation;
import com.google.android.play.core.assetpacks.ShimAssetPackLocation;

import java.io.File;

/** Reports the extended pack in the app's files dir to the engine's getPackLocation(); null until it is there. */
public final class AssetShim {

    static final String PACK_NAME = "asset_pack_extended";
    static final String SENTINEL = "dso/index.data";

    private static volatile Context appContext;

    private AssetShim() {
    }

    public static AssetPackLocation getPackLocation(String packName) {
        if (!PACK_NAME.equals(packName)) return null;
        File dir = packDir();
        if (dir == null || !new File(dir, SENTINEL).exists()) return null;
        return new ShimAssetPackLocation(dir.getPath());
    }

    public static boolean isPackPresent() {
        File dir = packDir();
        return dir != null && new File(dir, SENTINEL).exists();
    }

    private static File packDir() {
        Context ctx = appContext();
        return ctx == null ? null : new File(ctx.getFilesDir(), PACK_NAME);
    }

    private static Context appContext() {
        Context c = appContext;
        if (c != null) return c;
        try {
            c = (Context) Class.forName("android.app.ActivityThread")
                    .getMethod("currentApplication").invoke(null);
            appContext = c;
        } catch (Throwable ignored) {
            // not attached yet: no pack
        }
        return c;
    }
}
