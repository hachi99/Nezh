package com.nezhlabs.nezh.playback;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Test-only covers that arrive late on purpose (CastForegroundTest, D1 R1). Opening
 * {@code content://com.nezhlabs.nezh.test.cover/<id>} waits until the test releases {@code <id>},
 * as a slow disk or a big cover would, but at a moment the test chooses; then it serves a small PNG,
 * or fails if the test asked for a failure. It runs in its own process of the test APK, like the
 * other test providers (Java: that process has no Kotlin runtime), so the test drives it through
 * {@link #call} ({@link #release}, {@link #fail}, {@link #wasOpened}). It writes only its own cache.
 */
public final class TestCoverProvider extends ContentProvider {
    public static final String AUTHORITY = "com.nezhlabs.nezh.test.cover";
    private static final String RELEASE = "release";
    private static final String FAIL = "fail";
    private static final String OPENED = "opened";

    private static final ConcurrentHashMap<String, CountDownLatch> GATES = new ConcurrentHashMap<>();
    private static final Set<String> OPENED_IDS = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static final Set<String> FAILING = Collections.newSetFromMap(new ConcurrentHashMap<>());

    private static CountDownLatch gate(String id) {
        CountDownLatch latch = GATES.get(id);
        if (latch != null) return latch;
        GATES.putIfAbsent(id, new CountDownLatch(1));
        return GATES.get(id);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (arg == null) throw new IllegalArgumentException("no cover id");
        switch (method) {
            case RELEASE:
                gate(arg).countDown();
                return null;
            case FAIL:
                FAILING.add(arg);
                gate(arg).countDown();
                return null;
            case OPENED:
                Bundle result = new Bundle();
                result.putBoolean(OPENED, OPENED_IDS.contains(arg));
                return result;
            default:
                throw new IllegalArgumentException(method);
        }
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String id = uri.getLastPathSegment();
        if (id == null) throw new FileNotFoundException(uri.toString());
        OPENED_IDS.add(id);
        try {
            // Bounded: a test that never releases gets the cover after this long, never a stuck thread.
            gate(id).await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new FileNotFoundException("interrupted");
        }
        if (FAILING.contains(id)) throw new FileNotFoundException("cover " + id + " fails on purpose");
        File file = new File(getContext().getCacheDir(), "test-cover-" + id + ".png");
        if (!file.exists()) {
            Bitmap bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
            bitmap.eraseColor(Color.BLUE);
            try (OutputStream out = new FileOutputStream(file)) {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
            } catch (IOException e) {
                throw new FileNotFoundException(e.toString());
            }
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return "image/png";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }

    // --- The test's side (it runs in the app's process) ---------------------------------------------

    public static Uri uri(String id) {
        return Uri.parse("content://" + AUTHORITY + "/" + id);
    }

    private static Bundle call(Context context, String method, String id) {
        return context.getContentResolver().call(Uri.parse("content://" + AUTHORITY), method, id, null);
    }

    /** The cover {@code id} is served now. */
    public static void release(Context context, String id) {
        call(context, RELEASE, id);
    }

    /** The cover {@code id} fails now. */
    public static void fail(Context context, String id) {
        call(context, FAIL, id);
    }

    /** Someone started loading cover {@code id} (it is waiting for the test). */
    public static boolean wasOpened(Context context, String id) {
        Bundle result = call(context, OPENED, id);
        return result != null && result.getBoolean(OPENED);
    }
}
