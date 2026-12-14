package com.hilex.app.eval;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Random;

/** Standalone test APK. Only the painted swatch tells the observer which catalogue item to search for. */
public final class SearchAndFilesActivity extends Activity {
    private TextView receipt;
    private int submissions;
    private String productCode;
    private android.os.ResultReceiver observer;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        receipt = new TextView(this);
        receipt.setText(getIntent().getStringExtra("launch"));
        root.addView(receipt, -1, 100);
        String page = getIntent().getStringExtra("page");
        if ("files".equals(page) || "remove".equals(page)) {
            LinearLayout panes = new LinearLayout(this);
            panes.addView(pane("Archive", 1, false), new LinearLayout.LayoutParams(0, 560, 1));
            panes.addView(pane("Downloads", 9, "remove".equals(page)), new LinearLayout.LayoutParams(0, 560, 1));
            root.addView(panes);
        } else if ("multiline".equals(page)) {
            EditText editor = new EditText(this);
            editor.setSingleLine(false);
            editor.setText("abCDxy");
            root.addView(editor, -1, 300);
            EditText other = new EditText(this);
            other.setSingleLine(true);
            other.setText("other");
            other.setOnEditorActionListener((view, action, event) -> {
                submit("other", other);
                return true;
            });
            root.addView(other, -1, 150);
            editor.requestFocus();
            editor.setSelection(2, 4);
        } else {
            search(root, "button".equals(page));
        }
        setContentView(root);
    }

    private void search(LinearLayout root, boolean button) {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            observer = getIntent().getParcelableExtra("searchObserver", android.os.ResultReceiver.class);
        } else {
            @SuppressWarnings("deprecation")
            android.os.ResultReceiver receiver = getIntent().getParcelableExtra("searchObserver");
            observer = receiver;
        }
        if (observer != null) productCode = Integer.toString(100000 + new Random().nextInt(900000));
        View swatch = new View(this) {
            @Override protected void onDraw(android.graphics.Canvas canvas) {
                super.onDraw(canvas);
                if (productCode == null) return;
                android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                paint.setTextSize(110);
                paint.setTextAlign(android.graphics.Paint.Align.CENTER);
                canvas.drawText(productCode, getWidth() / 2f, 144, paint);
            }
        };
        swatch.setBackgroundColor(new Random().nextBoolean() ? Color.CYAN : Color.MAGENTA);
        root.addView(swatch, -1, 210);
        EditText query = new EditText(this);
        query.setSingleLine(true);
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        query.setText("old query");
        query.setSelection(2, 5);
        query.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            // Enter can deliver both key phases with the editor action on Android 14+.
            if (event == null || event.getAction() == android.view.KeyEvent.ACTION_DOWN) submit("ime", query);
            return true;
        });
        root.addView(query, -1, 150);
        if (button) {
            Button submit = new Button(this);
            submit.setText("Search");
            submit.setOnClickListener(view -> submit("button", query));
            root.addView(submit, -1, 140);
        }
        query.setFocusableInTouchMode(true);
        query.requestFocus();
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
    }

    private void submit(String source, EditText query) {
        String match = "none";
        for (String item : new String[]{"cyan vase", "magenta scarf"}) {
            if (item.startsWith(query.getText().toString())) match = item;
        }
        if (observer != null) {
            boolean found = productCode.contentEquals(query.getText());
            match = found ? "Blue vase" : "Not found";
            Bundle result = new Bundle();
            result.putString("source", source);
            result.putBoolean("matched", found);
            receipt.setText(source + " " + (++submissions) + " " + match);
            observer.send(submissions, result);
        } else {
            receipt.setText(source + " " + (++submissions) + " " + match);
        }
    }

    private ScrollView pane(String name, int target, boolean remove) {
        ScrollView pane = new ScrollView(this);
        pane.setContentDescription(name);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < 12; i++) {
            TextView row = new TextView(this);
            row.setText(i == target ? "report.pdf" : "file-" + i + ".pdf");
            row.setOnLongClickListener(view -> {
                receipt.setText(name + "/" + row.getText() + " " + (++submissions));
                return true;
            });
            list.addView(row, -1, 140);
        }
        pane.addView(list);
        if (remove) pane.setOnScrollChangeListener((view, x, y, oldX, oldY) -> {
            if (y > 0) view.setVisibility(View.GONE);
        });
        return pane;
    }
}
