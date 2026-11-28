package com.flightpricemonitor.app.util;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/** 本地头像：存到应用私有目录，无需相册持久权限。 */
public final class AvatarHelper {

    private static final String FILE_NAME = "avatar.jpg";
    private static final int MAX_EDGE = 512;

    private AvatarHelper() {
    }

    public static File file(Context context) {
        return new File(context.getApplicationContext().getFilesDir(), FILE_NAME);
    }

    public static boolean exists(Context context) {
        File f = file(context);
        return f.isFile() && f.length() > 0;
    }

    public static Bitmap load(Context context) {
        File f = file(context);
        if (!f.isFile() || f.length() <= 0) {
            return null;
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
        int sample = 1;
        int w = Math.max(1, bounds.outWidth);
        int h = Math.max(1, bounds.outHeight);
        while (w / sample > MAX_EDGE || h / sample > MAX_EDGE) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        return BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
    }

    public static boolean saveFromUri(Context context, Uri uri) {
        if (uri == null) {
            return false;
        }
        InputStream in = null;
        FileOutputStream out = null;
        try {
            in = context.getContentResolver().openInputStream(uri);
            if (in == null) {
                return false;
            }
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(in, null, bounds);
            in.close();
            in = context.getContentResolver().openInputStream(uri);
            if (in == null) {
                return false;
            }
            int sample = 1;
            int w = Math.max(1, bounds.outWidth);
            int h = Math.max(1, bounds.outHeight);
            while (w / sample > MAX_EDGE || h / sample > MAX_EDGE) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap bmp = BitmapFactory.decodeStream(in, null, opts);
            if (bmp == null) {
                return false;
            }
            File dest = file(context);
            out = new FileOutputStream(dest);
            bmp.compress(Bitmap.CompressFormat.JPEG, 88, out);
            out.flush();
            bmp.recycle();
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Throwable ignored) {
            }
            try {
                if (out != null) {
                    out.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    public static void clear(Context context) {
        File f = file(context);
        if (f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }
}
