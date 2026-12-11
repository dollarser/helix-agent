package com.hilex.app.eval;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

/** Test-only independent oracle. Java avoids depending on the target APK's Kotlin runtime. */
public final class CapabilityFixtureStateProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri uri, String[] projection, String selection,
            String[] selectionArgs, String sortOrder) {
        if ("/click".equals(uri.getPath())) {
            SharedPreferences prefs = getContext().getSharedPreferences("ui-goal-kill-counter", 0);
            MatrixCursor cursor = new MatrixCursor(new String[] {"clicks"});
            cursor.addRow(new Object[] {prefs.getInt("clicks", -1)});
            return cursor;
        }
        if ("/background".equals(uri.getPath())) {
            SharedPreferences prefs = getContext().getSharedPreferences("background-fixture", 0);
            MatrixCursor cursor = new MatrixCursor(new String[] {"display", "clicks", "visual", "scrollY"});
            cursor.addRow(new Object[] {prefs.getInt("display", -1), prefs.getInt("clicks", 0), prefs.getInt("visual", 0), prefs.getInt("scrollY", 0)});
            return cursor;
        }
        if ("/dynamic".equals(uri.getPath())) {
            SharedPreferences prefs = getContext().getSharedPreferences("background-fixture", 0);
            MatrixCursor cursor = new MatrixCursor(new String[] {"clicks"});
            cursor.addRow(new Object[] {prefs.getInt("dynamicClicks", -1)});
            return cursor;
        }
        if ("/touch".equals(uri.getPath())) {
            SharedPreferences prefs = getContext().getSharedPreferences("touch-review", 0);
            MatrixCursor cursor = new MatrixCursor(new String[] {"x", "y", "clicks", "event"});
            cursor.addRow(new Object[] {prefs.getInt("x", 0), prefs.getInt("y", 0),
                prefs.getInt("clicks", 0), prefs.getString("event", "")});
            return cursor;
        }
        if ("/install-ready".equals(uri.getPath())) {
            MatrixCursor cursor = new MatrixCursor(new String[] {"ready"});
            cursor.addRow(new Object[] {new java.io.File(getContext().getCacheDir(), "install-fixture.apk").isFile() ? 1 : 0});
            return cursor;
        }
        if (!"/result".equals(uri.getPath())) throw new IllegalArgumentException("Unknown fixture");
        SharedPreferences prefs = getContext().getSharedPreferences("capability-fixture", 0);
        MatrixCursor cursor = new MatrixCursor(new String[] {"result", "clicks", "notification", "scrollY"});
        cursor.addRow(new Object[] {prefs.getString("result", ""), prefs.getInt("clicks", 0), prefs.getInt("notification", -1), prefs.getInt("scrollY", 0)});
        return cursor;
    }
    static final String JOURNEY_CONTROL = "background-journey-control";
    static final String JOURNEY_PREFIX = "background-journey-";

    private android.os.Bundle visibleResult(String marker) {
        String host = getContext().getPackageName().replaceFirst("\\.test$", "");
        if (!host.equals(getCallingPackage())) throw new SecurityException("Expected host instrumentation");
        if (!"TEST_DONE:你好 Helix".equals(marker) && !"BACKGROUND_COUNT:1".equals(marker)) {
            throw new IllegalArgumentException("Unknown result marker");
        }
        java.util.concurrent.FutureTask<Boolean> read = new java.util.concurrent.FutureTask<>(() -> {
            for (android.view.View root : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                if (!root.hasWindowFocus() || root.getDisplay() == null ||
                        root.getDisplay().getDisplayId() != android.view.Display.DEFAULT_DISPLAY) continue;
                java.util.ArrayList<android.view.View> matches = new java.util.ArrayList<>();
                root.findViewsWithText(matches, marker, android.view.View.FIND_VIEWS_WITH_TEXT);
                for (android.view.View view : matches) {
                    if (view instanceof android.widget.TextView && view.isShown() &&
                            marker.contentEquals(((android.widget.TextView) view).getText()) &&
                            view.getGlobalVisibleRect(new android.graphics.Rect())) return true;
                }
            }
            return false;
        });
        android.os.Looper main = android.os.Looper.getMainLooper();
        if (android.os.Looper.myLooper() == main) read.run();
        else new android.os.Handler(main).post(read);
        try {
            android.os.Bundle result = new android.os.Bundle();
            result.putBoolean("visible", read.get(5, java.util.concurrent.TimeUnit.SECONDS));
            return result;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while reading the fixture window", error);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException error) {
            throw new IllegalStateException("Could not read the fixture window", error);
        }
    }

    @Override public synchronized android.os.Bundle call(String method, String session, android.os.Bundle extras) {
        if ("result-visible".equals(method)) return visibleResult(session);
        if (!method.startsWith("journey-")) return super.call(method, session, extras);
        android.content.Context context = getContext();
        String host = context.getPackageName().replaceFirst("\\.test$", "");
        if (!host.equals(getCallingPackage())) throw new SecurityException("Expected host instrumentation");
        if (session == null || !session.matches("[A-Za-z0-9_-]{1,128}")) throw new IllegalArgumentException("Invalid session");
        SharedPreferences control = context.getSharedPreferences(JOURNEY_CONTROL, 0);
        SharedPreferences run = context.getSharedPreferences(JOURNEY_PREFIX + session, 0);
        android.os.Bundle result = new android.os.Bundle();
        switch (method) {
            case "journey-begin":
                if (run.contains("session")) throw new IllegalStateException("Journey session already used");
                if (!run.edit().putString("session", session).commit() || !control.edit().putString("session", session).commit()) {
                    throw new IllegalStateException("Could not arm fixture");
                }
                break;
            case "journey-read":
                result.putString("facts", new org.json.JSONObject(run.getAll()).toString());
                // Query fixture-owned tasks without opening another UiAutomation connection.
                android.app.ActivityManager manager = context.getSystemService(android.app.ActivityManager.class);
                java.util.ArrayList<Integer> tasks = new java.util.ArrayList<>();
                for (android.app.ActivityManager.AppTask task : manager.getAppTasks()) {
                    tasks.add(task.getTaskInfo().taskId);
                }
                result.putIntegerArrayList("tasks", tasks);
                SharedPreferences last = context.getSharedPreferences("background-fixture", 0);
                result.putInt("lastFixtureTask", last.getInt("task", -1));
                result.putInt("lastFixtureDisplay", last.getInt("display", -1));
                break;
            case "journey-end":
                if (session.equals(control.getString("session", null)) && !control.edit().remove("session").commit()) {
                    throw new IllegalStateException("Could not disarm fixture");
                }
                break;
            default: throw new IllegalArgumentException("Unknown journey operation");
        }
        return result;
    }

    @Override public String getType(Uri uri) { return "vnd.android.cursor.item/helix-eval"; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
