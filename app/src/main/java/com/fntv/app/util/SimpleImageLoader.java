package com.fntv.app.util;

import com.fntv.app.R;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.AsyncTask;
import android.util.LruCache;
import android.util.Log;
import android.widget.ImageView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 简易图片加载器 - 使用 OkHttp（自动经过 AuthInterceptor 签名）
 * 兼容 Android 4.4+
 */
public class SimpleImageLoader {

    private static final String TAG = "ImageLoader";
    private static final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(32 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap bitmap) {
            return bitmap.getByteCount();
        }
    };

    /** 加载图片（使用 OkHttpClient，自动携带认证头） */
    public static void load(String url, ImageView view, OkHttpClient client) {
        if (url == null || url.isEmpty()) {
            view.setImageBitmap(null);
            view.setBackgroundColor(c(view.getContext(), R.color.bg_placeholder));
            return;
        }

        Bitmap cached = cache.get(url);
        if (cached != null) {
            showImage(view, cached, false);
            return;
        }

        // Android 4.4 AsyncTask 默认串行，用线程池实现并行下载
        new ImageLoadTask(view, client).executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR, url);
    }

    /** 缓存直读：命中即同步出图，跳过懒加载节流链（重建帧时消除渐进刷新感） */
    public static android.graphics.Bitmap getCached(String url) {
        return url != null ? cache.get(url) : null;
    }

    public static android.graphics.Bitmap getCachedBlur(String url) {
        return url != null ? cache.get(url + "#blur") : null;
    }

    public static void clearCache() {
        cache.evictAll();
    }

    /** 加载模糊背景图：按 ~24px 宽降采样解码，ImageView 放大时双线性插值天然糊——用于只有竖版海报时横铺 hero 背景（Plex 式兜底） */
    public static void loadBlur(String url, ImageView view, OkHttpClient client) {
        if (url == null || url.isEmpty()) {
            view.setImageBitmap(null);
            view.setBackgroundColor(c(view.getContext(), R.color.bg_placeholder_dark));
            return;
        }
        final String key = url + "#blur";
        Bitmap cached = cache.get(key);
        if (cached != null) {
            view.setScaleType(ImageView.ScaleType.FIT_XY);
            showImage(view, cached, false);
            return;
        }
        view.setScaleType(ImageView.ScaleType.FIT_XY);
        new BlurLoadTask(view, client).executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR, url);
    }

    @SuppressWarnings("deprecation")
    private static int c(android.content.Context ctx, int colorId) {
        return ctx.getResources().getColor(colorId);
    }

    /** 宪法·连续性：图片永不啪地弹出——180ms alpha 淡入（hero 镜像换图时即 crossfade 感） */
    private static void showImage(ImageView view, Bitmap bmp, boolean fade) {
        // shimmer 清理：位图到达即移除盖在海报上的高光带
        if (view.getParent() instanceof android.widget.FrameLayout) {
            android.widget.FrameLayout fw = (android.widget.FrameLayout) view.getParent();
            for (int i = fw.getChildCount() - 1; i >= 0; i--) {
                if ("shimmer".equals(fw.getChildAt(i).getTag())) fw.removeViewAt(i);
            }
        }
        // 缓存命中直出（不淡入）：返回重建浏览帧时海报瞬时呈现，消除“刷新感”；仅网络新图淡入
        if (!fade || !view.isAttachedToWindow()) {
            view.setAlpha(1f);
            view.setImageBitmap(bmp);
            return;
        }
        view.setAlpha(0f);
        view.setImageBitmap(bmp);
        view.animate().alpha(1f).setDuration(180).start();
    }

    private static class BlurLoadTask extends AsyncTask<String, Void, Bitmap> {
        private final ImageView imageView;
        private final OkHttpClient client;

        BlurLoadTask(ImageView imageView, OkHttpClient client) {
            this.imageView = imageView;
            this.client = client;
        }

        @Override
        protected Bitmap doInBackground(String... params) {
            try {
                Request request = new Request.Builder().url(params[0]).build();
                Response response = client.newCall(request).execute();
                if (response.code() != 200 || response.body() == null) return null;
                InputStream input = response.body().byteStream();
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = input.read(buf)) != -1) baos.write(buf, 0, n);
                input.close();
                byte[] data = baos.toByteArray();

                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inPreferredConfig = Bitmap.Config.RGB_565;
                o.inSampleSize = Math.max(1, Math.max(bounds.outWidth / 24, bounds.outHeight / 14));
                Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length, o);
                if (bmp != null) cache.put(params[0] + "#blur", bmp);
                return bmp;
            } catch (Exception e) {
                return null;
            }
        }

        @Override
        protected void onPostExecute(Bitmap bmp) {
            if (bmp != null) {
                imageView.setScaleType(ImageView.ScaleType.FIT_XY);
                showImage(imageView, bmp, false);
            } else {
                imageView.setBackgroundColor(c(imageView.getContext(), R.color.bg_placeholder_dark));
            }
        }
    }

    private static class ImageLoadTask extends AsyncTask<String, Void, Bitmap> {
        private final ImageView imageView;
        private final OkHttpClient client;

        ImageLoadTask(ImageView imageView, OkHttpClient client) {
            this.imageView = imageView;
            this.client = client;
        }

        @Override
        protected Bitmap doInBackground(String... params) {
            String urlStr = params[0];
            try {
                Request request = new Request.Builder()
                        .url(urlStr)
                        .build();

                Response response = client.newCall(request).execute();
                int code = response.code();
                String contentType = response.header("Content-Type");
                long len = response.body() != null ? response.body().contentLength() : -1;
                // Log.d(TAG, "HTTP " + code + " type=" + contentType + " len=" + len + " " + urlStr);

                if (code != 200) return null;

                // 不是图片就打印并跳过
                if (contentType != null && !contentType.contains("image")) {
                    String body = response.body() != null ? response.body().string() : "";
                    String snippet = body.length() > 200 ? body.substring(0, 200) : body;
                    Log.w(TAG, "NOT_IMAGE: " + snippet);
                    return null;
                }

                // 读取图片字节
                InputStream input = response.body().byteStream();
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = input.read(buf)) != -1) baos.write(buf, 0, n);
                input.close();
                byte[] imageData = baos.toByteArray();

                // 三重解码尝试
                Bitmap bitmap = tryDecode(imageData);

                if (bitmap != null) {
                    cache.put(urlStr, bitmap);
                    Log.d(TAG, "OK (" + bitmap.getWidth() + "x" + bitmap.getHeight() + ")");
                } else {
                    Log.e(TAG, "DECODE_FAILED");
                }
                return bitmap;
            } catch (Exception e) {
                Log.e(TAG, "FAIL: " + e.getMessage());
                return null;
            }
        }

        @Override
        protected void onPostExecute(Bitmap bitmap) {
            if (bitmap != null) {
                showImage(imageView, bitmap, true);
            } else {
                imageView.setBackgroundColor(c(imageView.getContext(), R.color.bg_placeholder));
            }
        }
    }

    /**
     * 片名 logo 加载：保留 alpha（透明底必须 ARGB，RGB_565 会把透明填成黑/白），
     * 出图后按真实高宽比回填 ImageView 高度，避免固定高度把宽幅 logo 压扁或留大片空白。
     * maxWidthPx/maxHeightPx 为布局上限，超出即等比缩到内接。
     */
    public static void loadLogo(String url, final ImageView view, OkHttpClient client,
                                final int maxWidthPx, final int maxHeightPx, final Runnable onReady) {
        if (url == null || url.isEmpty()) { if (onReady != null) onReady.run(); return; }
        Bitmap cached = cache.get(url);
        if (cached != null) {
            applyLogo(view, cached, maxWidthPx, maxHeightPx);
            if (onReady != null) onReady.run();
            return;
        }
        new LogoLoadTask(view, client, maxWidthPx, maxHeightPx, onReady)
                .executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR, url);
    }

    /** 按位图真实比例设置视图尺寸：宽不超上限、高不超上限，等比内接 */
    private static void applyLogo(ImageView view, Bitmap bmp, int maxWidthPx, int maxHeightPx) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        if (w <= 0 || h <= 0) return;
        float scale = Math.min(1f, Math.min((float) maxWidthPx / w, (float) maxHeightPx / h));
        android.view.ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp == null) return;
        lp.width = Math.round(w * scale);
        lp.height = Math.round(h * scale);
        view.setLayoutParams(lp);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setImageBitmap(bmp);
    }

    private static class LogoLoadTask extends AsyncTask<String, Void, Bitmap> {
        private final ImageView imageView;
        private final OkHttpClient client;
        private final int maxWidthPx, maxHeightPx;
        private final Runnable onReady;

        LogoLoadTask(ImageView view, OkHttpClient client, int maxWidthPx, int maxHeightPx, Runnable onReady) {
            this.imageView = view; this.client = client;
            this.maxWidthPx = maxWidthPx; this.maxHeightPx = maxHeightPx; this.onReady = onReady;
        }

        @Override
        protected Bitmap doInBackground(String... params) {
            try {
                Response response = client.newCall(new Request.Builder().url(params[0]).build()).execute();
                if (response.code() != 200 || response.body() == null) return null;
                InputStream input = response.body().byteStream();
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = input.read(buf)) != -1) baos.write(buf, 0, n);
                input.close();
                byte[] data = baos.toByteArray();
                // logo 必须保 alpha：直接用 ARGB_8888，不做 RGB_565 降级
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inPreferredConfig = Bitmap.Config.ARGB_8888;
                Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length, o);
                if (bmp != null) cache.put(params[0], bmp);
                return bmp;
            } catch (Exception e) {
                Log.w(TAG, "logo 加载失败: " + e.getMessage());
                return null;
            }
        }

        @Override
        protected void onPostExecute(Bitmap bmp) {
            if (bmp != null) applyLogo(imageView, bmp, maxWidthPx, maxHeightPx);
            if (onReady != null) onReady.run();
        }
    }

    private static Bitmap tryDecode(byte[] data) {
        Bitmap bmp = null;
        if (bmp == null) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            o.inPurgeable = true;
            o.inInputShareable = true;
            try { bmp = BitmapFactory.decodeByteArray(data, 0, data.length, o); } catch (Exception ignored) {}
        }
        if (bmp == null) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            o.inPurgeable = true;
            o.inInputShareable = true;
            try { bmp = BitmapFactory.decodeByteArray(data, 0, data.length, o); } catch (Exception ignored) {}
        }
        if (bmp == null) {
            try { bmp = BitmapFactory.decodeByteArray(data, 0, data.length); } catch (Exception ignored) {}
        }
        return bmp;
    }
}
