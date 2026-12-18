package local.snaprelay;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.Display;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.widget.Toast;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;

public final class ShotService extends Service {
    static final String CONSENT_DATA = "local.snaprelay.CONSENT_DATA";
    private static final String CHANNEL = "snaprelay.screenshot";
    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private boolean listening;
    private boolean started;
    private volatile boolean finished;

    private final MediaProjection.Callback callback = new MediaProjection.Callback() {
        @Override public void onStop() {
            if (projection != null) finishShot(null);
        }
    };

    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            finishShot(null);
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (finished) stopSelf(startId);
        if (started || finished) return START_NOT_STICKY;
        started = true;
        try {
            NotificationManager notifications = getSystemService(NotificationManager.class);
            notifications.createNotificationChannel(new NotificationChannel(CHANNEL,
                    "Screenshots", NotificationManager.IMPORTANCE_LOW));
            Notification notice = new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_menu_camera)
                    .setContentTitle("Taking one screenshot")
                    .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                    .setOngoing(true).build();
            startForeground(301, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);

            Intent grant = intent == null ? null : intent.getParcelableExtra(CONSENT_DATA, Intent.class);
            if (grant == null || !ShotActivity.unlocked(this)) {
                finishShot(null);
                return START_NOT_STICKY;
            }
            registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED);
            listening = true;
            projection = getSystemService(MediaProjectionManager.class)
                    .getMediaProjection(Activity.RESULT_OK, grant);
            projection.registerCallback(callback, main);
            main.postDelayed(new Runnable() {
                @Override public void run() { finishShot("Screenshot timed out"); }
            }, 5000);
            // Let the permission dialog and translucent activity leave before mirroring.
            main.postDelayed(new Runnable() {
                @Override public void run() { capture(); }
            }, 400);
        } catch (RuntimeException denied) {
            finishShot("Could not start screenshot");
        }
        return START_NOT_STICKY;
    }

    private void capture() {
        if (finished || !ShotActivity.unlocked(this)) {
            finishShot(null);
            return;
        }
        try {
            Display screen = getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            Context window = createWindowContext(screen, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
            WindowMetrics metrics = window.getSystemService(WindowManager.class).getMaximumWindowMetrics();
            Rect bounds = metrics.getBounds();
            int width = bounds.width(), height = bounds.height();
            int dpi = window.getResources().getConfiguration().densityDpi;
            reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
            reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                @Override public void onImageAvailable(ImageReader source) { receive(source); }
            }, main);
            // Non-secure display: Android redacts protected surfaces.
            display = projection.createVirtualDisplay("SnapRelay screenshot", width, height, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, main);
            if (display == null) finishShot("Screen capture unavailable");
        } catch (RuntimeException | OutOfMemoryError failure) {
            finishShot("Could not capture screen");
        }
    }

    private void receive(ImageReader source) {
        if (source != reader || finished) return;
        if (!ShotActivity.unlocked(this)) {
            finishShot(null);
            return;
        }
        final Bitmap bitmap;
        try (Image image = source.acquireLatestImage()) {
            if (image == null) return;
            bitmap = copyFrame(image);
        } catch (RuntimeException | OutOfMemoryError failure) {
            finishShot("Could not capture screen");
            return;
        }
        releaseProjection();
        main.removeCallbacksAndMessages(null);
        main.postDelayed(new Runnable() {
            @Override public void run() { finishShot("Saving screenshot timed out"); }
        }, 20000);
        try {
            new Thread(new Runnable() {
                @Override public void run() {
                    boolean saved = save(bitmap);
                    bitmap.recycle();
                    main.post(new Runnable() {
                        @Override public void run() {
                            finishShot(saved ? "Saved to Pictures/SnapRelay" : "Could not save screenshot");
                        }
                    });
                }
            }, "SnapRelay-PNG").start();
        } catch (RuntimeException | OutOfMemoryError failure) {
            bitmap.recycle();
            finishShot("Could not save screenshot");
        }
    }

    private static Bitmap copyFrame(Image image) {
        Image.Plane plane = image.getPlanes()[0];
        int width = image.getWidth(), height = image.getHeight();
        int stride = plane.getRowStride(), rowBytes = width * 4;
        if (plane.getPixelStride() != 4 || stride < rowBytes) throw new IllegalStateException();
        ByteBuffer pixels = plane.getBuffer();
        if (stride != rowBytes) {
            // The final row need not include trailing padding.
            ByteBuffer packed = ByteBuffer.allocate(rowBytes * height);
            int offset = pixels.position();
            for (int y = 0; y < height; y++, offset += stride) {
                pixels.limit(offset + rowBytes);
                pixels.position(offset);
                packed.put(pixels);
            }
            packed.rewind();
            pixels = packed;
        }
        Bitmap result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        result.copyPixelsFromBuffer(pixels);
        return result;
    }

    private boolean save(Bitmap bitmap) {
        ContentResolver resolver = getContentResolver();
        Uri uri = null;
        boolean published = false;
        try {
            if (finished || !ShotActivity.unlocked(this)) return false;
            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME, "SnapRelay_" + System.currentTimeMillis() + ".png");
            values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
            values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/SnapRelay");
            values.put(MediaStore.Images.Media.IS_PENDING, 1);
            uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (uri == null) return false;
            try (OutputStream stream = resolver.openOutputStream(uri)) {
                if (stream == null || !bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) return false;
            }
            if (finished || !ShotActivity.unlocked(this)) return false;
            values.clear();
            values.put(MediaStore.Images.Media.IS_PENDING, 0);
            published = resolver.update(uri, values, null, null) == 1;
            return published;
        } catch (IOException | RuntimeException | OutOfMemoryError failure) {
            return false;
        } finally {
            if (uri != null && !published) {
                try { resolver.delete(uri, null, null); } catch (RuntimeException ignored) {}
            }
        }
    }

    private void releaseProjection() {
        if (projection != null) {
            try { projection.unregisterCallback(callback); } catch (RuntimeException ignored) {}
            try { projection.stop(); } catch (RuntimeException ignored) {}
            projection = null;
        }
        if (display != null) {
            try { display.release(); } catch (RuntimeException ignored) {}
            display = null;
        }
        if (reader != null) {
            try { reader.close(); } catch (RuntimeException ignored) {}
            reader = null;
        }
    }

    private void cleanup() {
        finished = true;
        main.removeCallbacksAndMessages(null);
        releaseProjection();
        if (listening) {
            try { unregisterReceiver(screenOff); } catch (RuntimeException ignored) {}
            listening = false;
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
    }

    private void finishShot(String message) {
        if (finished) return;
        cleanup();
        stopSelf();
        if (message != null && ShotActivity.unlocked(this)) {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        }
    }

    @Override public void onDestroy() {
        if (!finished) cleanup();
        super.onDestroy();
    }
}
