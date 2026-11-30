package com.grara.claudealarm;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.text.InputFilter;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.Spinner;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final int ACCENT = 0xFFD97757;
    private static final int BG = 0xFFF6F3EE;
    private static final int TEXT = 0xFF2B2A27;
    private static final int SUB = 0xFF7A766E;

    static volatile boolean visible;
    private final Handler h = new Handler(Looper.getMainLooper());
    private TextView statusView, warnView, versionView;
    private android.widget.Switch alertSwitch;
    private boolean syncingSwitch;
    private LinearLayout listView;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refreshStatus();
            h.postDelayed(this, 2000);
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(BG);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        Notifier.ensureChannels(this);
        buildUi();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        ListenService.start(this);
        handleOpen(getIntent());
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handleOpen(i);
    }

    @Override protected void onResume() {
        super.onResume();
        visible = true;
        ListenService.onNewMessage = this::refreshList;
        refreshList();
        h.post(tick);
        Updater.checkIfDue(this, Updater.OPEN_INTERVAL_MS);
    }

    @Override protected void onPause() {
        super.onPause();
        visible = false;
        ListenService.onNewMessage = null;
        h.removeCallbacks(tick);
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private GradientDrawable round(int color, float r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(r));
        return g;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button button(String label, boolean primary, View.OnClickListener l) {
        Button btn = new Button(this);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTextSize(14);
        btn.setTextColor(primary ? Color.WHITE : TEXT);
        btn.setBackground(round(primary ? ACCENT : 0xFFE9E4DC, 12));
        btn.setOnClickListener(l);
        btn.setStateListAnimator(null);
        return btn;
    }

    private void buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.setFitsSystemWindows(true); // Android 15 의 화면 끝까지 그리기에서 상태바/내비바에 가리지 않게
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(22), dp(18), dp(24));
        sv.addView(root);

        root.addView(text("🔔 클로드 알람", 26, TEXT, true));
        TextView sub = text("PC의 클로드가 작업을 끝내면 요청 내용과 결과를 알려줍니다.", 14, SUB, false);
        sub.setPadding(0, dp(4), 0, dp(14));
        root.addView(sub);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(Color.WHITE, 16));
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        alertSwitch = new android.widget.Switch(this);
        alertSwitch.setTextSize(16);
        alertSwitch.setTextColor(TEXT);
        alertSwitch.setTypeface(Typeface.DEFAULT_BOLD);
        alertSwitch.setPadding(0, 0, 0, dp(8));
        alertSwitch.setOnCheckedChangeListener((b, on) -> {
            if (syncingSwitch) return;
            Prefs.setAlertsOn(this, on);
            Notifier.refreshService(this);
            refreshStatus();
            Toast.makeText(this, on ? "🔔 알림을 받아요" : "🔕 알림을 끕니다. 받은 내용은 기록에만 남아요.",
                    Toast.LENGTH_SHORT).show();
        });
        card.addView(alertSwitch);
        statusView = text("", 15, TEXT, true);
        card.addView(statusView);
        warnView = text("", 13, 0xFFB3261E, false);
        warnView.setPadding(0, dp(6), 0, 0);
        card.addView(warnView);
        versionView = text("", 12, SUB, false);
        versionView.setPadding(0, dp(6), 0, 0);
        versionView.setOnClickListener(v -> {
            Updater.checkIfDue(this, 0);
            Toast.makeText(this, "업데이트 확인 중…", Toast.LENGTH_SHORT).show();
        });
        card.addView(versionView);
        root.addView(card);

        LinearLayout row0 = new LinearLayout(this);
        row0.setPadding(0, dp(12), 0, 0);
        row0.addView(button("💬 클로드에게 명령", true, v -> composeCommand(null)),
                new LinearLayout.LayoutParams(0, dp(52), 1.2f));
        row0.addView(gap());
        row0.addView(button("📢 모두에게 공지", true, v -> composeCommand(null, true)),
                new LinearLayout.LayoutParams(0, dp(52), 1f));
        root.addView(row0);

        LinearLayout rowR = new LinearLayout(this);
        rowR.setPadding(0, dp(8), 0, 0);
        rowR.addView(button("🖥 PC 화면 보기 · 조종", true,
                v -> startActivity(new Intent(this, RemoteActivity.class))),
                new LinearLayout.LayoutParams(0, dp(52), 1f));
        root.addView(rowR);

        LinearLayout rowP = new LinearLayout(this);
        rowP.setPadding(0, dp(8), 0, 0);
        rowP.addView(button("⏻ PC 전원 (절전 · 깨우기 · 화면)", false, v -> powerMenu()),
                new LinearLayout.LayoutParams(0, dp(48), 1f));
        root.addView(rowP);

        LinearLayout row1 = new LinearLayout(this);
        row1.setPadding(0, dp(8), 0, 0);
        row1.addView(button("테스트 알림", false, v -> sendTest()), weight());
        row1.addView(gap());
        row1.addView(button("배터리 제한 해제", false, v -> askBattery()), weight());
        root.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setPadding(0, dp(8), 0, 0);
        row2.addView(button("연결 설정", false, v -> editSettings()), weight());
        row2.addView(gap());
        row2.addView(button("기록 지우기", false, v -> confirmClear()), weight());
        root.addView(row2);

        TextView hist = text("받은 알림", 17, TEXT, true);
        hist.setPadding(0, dp(22), 0, dp(8));
        root.addView(hist);

        listView = new LinearLayout(this);
        listView.setOrientation(LinearLayout.VERTICAL);
        root.addView(listView);

        setContentView(sv);
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, dp(48), 1f);
    }

    private View gap() {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(8), 1));
        return v;
    }

    private void refreshStatus() {
        boolean on = Prefs.alertsOn(this);
        syncingSwitch = true;
        alertSwitch.setChecked(on);
        syncingSwitch = false;
        alertSwitch.setText(on ? "🔔 알림 받기 (켜짐)" : "🔕 알림 받기 (꺼짐 · 기록만 남김)");
        statusView.setText("상태: " + ListenService.status);
        StringBuilder w = new StringBuilder();
        if (!getSystemService(NotificationManager.class).areNotificationsEnabled()) {
            w.append("⚠ 알림 권한이 꺼져 있어요. 설정에서 알림을 허용해 주세요.\n");
        }
        PowerManager pm = getSystemService(PowerManager.class);
        if (!pm.isIgnoringBatteryOptimizations(getPackageName())) {
            w.append("⚠ 배터리 제한 때문에 화면이 꺼지면 알림이 늦을 수 있어요. '배터리 제한 해제'를 눌러 주세요.\n");
        }
        if (Prefs.topic(this).isEmpty()) w.append("⚠ 토픽이 비어 있어요. '연결 설정'에서 입력해 주세요.\n");
        if (!Commander.ready(this)) w.append("⚠ 명령 보내기용 토픽/키가 없어요. '연결 설정'에서 입력해 주세요.\n");
        String up = Updater.status;
        versionView.setText("버전 v" + Updater.currentVersionName(this) + " · "
                + (up.isEmpty() ? "자동 업데이트 켜짐 (눌러서 지금 확인)" : up));
        warnView.setText(w.toString().trim());
        warnView.setVisibility(w.length() == 0 ? View.GONE : View.VISIBLE);
    }

    private void refreshList() {
        listView.removeAllViews();
        List<JSONObject> hist = Prefs.history(this);
        if (hist.isEmpty()) {
            TextView t = text("아직 받은 알림이 없어요.\n'테스트 알림'으로 연결을 확인해 보세요.", 14, SUB, false);
            t.setPadding(dp(4), dp(8), 0, 0);
            listView.addView(t);
            return;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("M/d HH:mm", Locale.KOREA);
        for (JSONObject e : hist) {
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setBackground(round(Color.WHITE, 14));
            item.setPadding(dp(14), dp(12), dp(14), dp(12));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            item.setLayoutParams(lp);

            String kind = Notifier.kind(e);
            LinearLayout top = new LinearLayout(this);
            top.setGravity(Gravity.CENTER_VERTICAL);
            boolean canAnswer = openAsk(e) != null;
            boolean canAdmin = !canAnswer && openAdmin(e) != null;
            TextView title = text(Notifier.emoji(kind) + " " + e.optString("title")
                    + (canAnswer ? "  👉 눌러서 답하기" : canAdmin ? "  👉 눌러서 승인/거절" : ""), 15,
                    canAnswer || canAdmin ? ACCENT : TEXT, true);
            top.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            top.addView(text(fmt.format(new Date(e.optLong("time") * 1000)), 12, SUB, false));
            item.addView(top);

            TextView body = text(Notifier.displayText(e.optString("message")), 13, 0xFF4A4740, false);
            body.setMaxLines(4);
            body.setEllipsize(android.text.TextUtils.TruncateAt.END);
            body.setPadding(0, dp(6), 0, 0);
            item.addView(body);

            item.setOnClickListener(v -> showFull(e));
            listView.addView(item);
        }
    }

    /** 아직 답할 수 있는 질문이면 그 데이터, 아니면 null (25분 넘은 질문은 PC 쪽에서 이미 닫힘) */
    private JSONObject openAsk(JSONObject e) {
        if (!Notifier.kind(e).equals("ask")) return null;
        JSONObject ask = Commander.parseAsk(this, e);
        if (ask == null || Prefs.isAskDone(this, ask.optString("qid"))) return null;
        if (System.currentTimeMillis() / 1000 - e.optLong("time") > 25 * 60) return null;
        return ask;
    }

    /** 클로드 질문에 답하는 창: 질문마다 선택지(한 개/여러 개) + 직접 입력 */
    private void answerDialog(JSONObject e, JSONObject ask) {
        String qid = ask.optString("qid");
        JSONArray qs = ask.optJSONArray("qs");
        if (qs == null) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        List<Runnable> collectors = new ArrayList<>();
        JSONArray answers = new JSONArray();
        boolean[] missing = new boolean[1];

        for (int i = 0; i < qs.length(); i++) {
            JSONObject q = qs.optJSONObject(i);
            if (q == null) continue;
            boolean multi = q.optBoolean("m");
            String head = q.optString("h");
            TextView qt = text((head.isEmpty() ? "" : "[" + head + "] ") + q.optString("q")
                    + (multi ? "  (여러 개 선택 가능)" : ""), 15, TEXT, true);
            qt.setPadding(0, i == 0 ? 0 : dp(14), 0, dp(4));
            box.addView(qt);
            JSONArray opts = q.optJSONArray("o");
            List<android.widget.CompoundButton> buttons = new ArrayList<>();
            android.widget.RadioGroup group = multi ? null : new android.widget.RadioGroup(this);
            for (int j = 0; opts != null && j < opts.length(); j++) {
                JSONObject o = opts.optJSONObject(j);
                String label = o.optString("l");
                String desc = o.optString("d");
                android.widget.CompoundButton cb = multi ? new CheckBox(this) : new android.widget.RadioButton(this);
                cb.setText(desc.isEmpty() ? label : label + "\n" + desc);
                cb.setTextColor(TEXT);
                cb.setTag(label);
                cb.setId(View.generateViewId());
                cb.setPadding(0, dp(4), 0, dp(4));
                buttons.add(cb);
                if (group != null) group.addView(cb); else box.addView(cb);
            }
            if (group != null) box.addView(group);
            EditText other = new EditText(this);
            other.setHint("직접 입력 (선택한 답 대신/추가로)");
            other.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            box.addView(other);
            final String question = q.optString("q");
            collectors.add(() -> {
                try {
                    JSONArray sel = new JSONArray();
                    for (android.widget.CompoundButton b : buttons) if (b.isChecked()) sel.put(b.getTag());
                    String o = other.getText().toString().trim();
                    if (sel.length() == 0 && o.isEmpty()) missing[0] = true;
                    answers.put(new JSONObject().put("q", question).put("sel", sel).put("other", o));
                } catch (Exception ignored) {}
            });
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("❓ " + e.optString("title"))
                .setView(sv)
                .setPositiveButton("답 보내기", null)
                .setNegativeButton("닫기", null)
                .create();
        dlg.setOnShowListener(x -> dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            missing[0] = false;
            while (answers.length() > 0) answers.remove(0);
            for (Runnable r : collectors) r.run();
            if (missing[0]) {
                Toast.makeText(this, "모든 질문에 답을 골라 주세요", Toast.LENGTH_SHORT).show();
                return;
            }
            dlg.dismiss();
            new Thread(() -> {
                String err = Commander.answer(this, qid, answers);
                h.post(() -> {
                    Toast.makeText(this, err == null ? "답을 보냈어요. 클로드가 이어서 작업해요." : err,
                            Toast.LENGTH_LONG).show();
                    getSystemService(NotificationManager.class).cancel(Notifier.askNotifId(qid));
                    refreshList();
                });
            }).start();
        }));
        dlg.show();
    }

    /** 아직 결정할 수 있는 관리자 요청이면 그 데이터, 아니면 null */
    private JSONObject openAdmin(JSONObject e) {
        if (!Notifier.kind(e).equals("admin")) return null;
        JSONObject a = Commander.parseAdmin(this, e);
        if (a == null || Prefs.isAskDone(this, "adm:" + a.optString("rid"))) return null;
        if (System.currentTimeMillis() / 1000 - e.optLong("time") > 30 * 60) return null;
        return a;
    }

    /** 관리자 권한 요청 검토: 명령 전체를 보고 PIN 으로 승인하거나 거절 */
    private void adminDialog(JSONObject e, JSONObject a) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        box.addView(text("이유: " + a.optString("reason", "(없음)") + "\n폴더: " + a.optString("cwd"), 13, SUB, false));
        TextView cmdView = text(a.optString("cmd"), 12, TEXT, false);
        cmdView.setTypeface(Typeface.MONOSPACE);
        cmdView.setTextIsSelectable(true);
        cmdView.setBackground(round(0xFFF1EDE6, 8));
        cmdView.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        box.addView(cmdView, lp);
        TextView warn = text("⚠ 이 명령이 PC에서 관리자 권한으로 실행돼요. 내용을 확인한 뒤 승인해 주세요.", 12, 0xFFB3261E, false);
        warn.setPadding(0, dp(8), 0, dp(4));
        box.addView(warn);
        EditText pin = new EditText(this);
        pin.setHint("PIN (PC에서 설치할 때 정한 숫자)");
        pin.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        pin.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8)});
        box.addView(pin);
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("🛡 " + e.optString("title"))
                .setView(sv)
                .setPositiveButton("승인", null)
                .setNegativeButton("거절", null)
                .setNeutralButton("나중에", null)
                .create();
        dlg.setOnShowListener(x -> {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String p = pin.getText().toString().trim();
                if (!p.matches("\\d{4,8}")) { Toast.makeText(this, "PIN 숫자 4~8자리를 넣어 주세요", Toast.LENGTH_SHORT).show(); return; }
                dlg.dismiss();
                Toast.makeText(this, "승인 보내는 중…", Toast.LENGTH_SHORT).show();
                sendAdmin(a, true, p);
            });
            dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> { dlg.dismiss(); sendAdmin(a, false, null); });
        });
        dlg.show();
    }

    private void sendAdmin(JSONObject a, boolean approve, String pin) {
        new Thread(() -> {
            String err = Commander.adminDecision(this, a, approve, pin);
            h.post(() -> {
                Toast.makeText(this, err != null ? err : approve
                        ? "승인을 보냈어요. PC가 PIN을 확인한 뒤 실행하고 결과를 알려 줘요." : "거절했어요.", Toast.LENGTH_LONG).show();
                if (err == null && !approve) {
                    getSystemService(NotificationManager.class).cancel(Notifier.adminNotifId(a.optString("rid")));
                }
            });
        }).start();
    }

    private void showFull(JSONObject e) {
        JSONObject ask = openAsk(e);
        if (ask != null) { answerDialog(e, ask); return; }
        JSONObject adm = openAdmin(e);
        if (adm != null) { adminDialog(e, adm); return; }
        TextView t = text(Notifier.displayText(e.optString("message")), 14, TEXT, false);
        t.setTextIsSelectable(true);
        t.setPadding(dp(20), dp(8), dp(20), dp(8));
        ScrollView sv = new ScrollView(this);
        sv.addView(t);
        Commander.Target target = Commander.target(this, e);
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(Notifier.emoji(Notifier.kind(e)) + " " + e.optString("title"))
                .setView(sv);
        if (target != null) {
            b.setPositiveButton("이어서 명령", (d, w) -> composeCommand(target))
                    .setNegativeButton("닫기", null);
        } else {
            b.setPositiveButton("닫기", null);
        }
        b
                .setNeutralButton("복사", (d, w) -> {
                    getSystemService(ClipboardManager.class)
                            .setPrimaryClip(ClipData.newPlainText("claude", Notifier.displayText(e.optString("message"))));
                    Toast.makeText(this, "복사했어요", Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private void handleOpen(Intent i) {
        if (i == null) return;
        String id = i.getStringExtra("open_id");
        if (id == null) return;
        i.removeExtra("open_id");
        for (JSONObject e : Prefs.history(this)) {
            if (id.equals(e.optString("id"))) { showFull(e); return; }
        }
    }

    private void sendTest() {
        final String server = Prefs.server(this), topic = Prefs.topic(this);
        new Thread(() -> {
            String result;
            try {
                JSONObject o = new JSONObject();
                o.put("topic", topic);
                o.put("title", "테스트 알림");
                o.put("message", "📝 요청: 연결 테스트\n\n💬 결과:\n폰 → 서버 → 폰 왕복이 잘 됩니다. 이제 PC의 클로드 작업이 끝나면 여기로 알림이 와요.");
                o.put("tags", new JSONArray().put("test"));
                HttpURLConnection c = (HttpURLConnection) new URL(server + "/").openConnection();
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setConnectTimeout(15000);
                c.setReadTimeout(15000);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream os = c.getOutputStream()) {
                    os.write(o.toString().getBytes(StandardCharsets.UTF_8));
                }
                int code = c.getResponseCode();
                c.disconnect();
                result = code == 200 ? "보냈어요. 몇 초 안에 알림이 와야 정상이에요." : "보내기 실패: HTTP " + code;
            } catch (Exception ex) {
                result = "보내기 실패: " + ex.getMessage();
            }
            final String r = result;
            h.post(() -> Toast.makeText(this, r, Toast.LENGTH_LONG).show());
        }).start();
    }

    private void askBattery() {
        PowerManager pm = getSystemService(PowerManager.class);
        try {
            if (!pm.isIgnoringBatteryOptimizations(getPackageName())) {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
            } else {
                Toast.makeText(this, "이미 해제되어 있어요", Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private void editSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(text("서버 주소", 13, SUB, false));
        EditText server = new EditText(this);
        server.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        server.setText(Prefs.server(this));
        box.addView(server);
        box.addView(text("토픽 (PC의 config.json 과 같아야 함)", 13, SUB, false));
        EditText topic = new EditText(this);
        topic.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        topic.setText(Prefs.topic(this));
        box.addView(topic);
        box.addView(text("명령 토픽 (config.json 의 cmd_topic)", 13, SUB, false));
        EditText cmdTopic = new EditText(this);
        cmdTopic.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        cmdTopic.setText(Prefs.cmdTopic(this));
        box.addView(cmdTopic);
        box.addView(text("서명 키 (config.json 의 secret)", 13, SUB, false));
        EditText secret = new EditText(this);
        secret.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        secret.setText(Prefs.secret(this));
        box.addView(secret);
        ScrollView boxScroll = new ScrollView(this);
        boxScroll.addView(box);
        new AlertDialog.Builder(this)
                .setTitle("연결 설정")
                .setView(boxScroll)
                .setPositiveButton("저장", (d, w) -> {
                    Prefs.setConnection(this, server.getText().toString(), topic.getText().toString(),
                            cmdTopic.getText().toString(), secret.getText().toString());
                    ListenService.reconnect(this);
                    Toast.makeText(this, "저장했어요. 다시 연결합니다.", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("취소", null)
                .show();
    }

    /** 명령 대상 하나 (열린 클로드 창 / 최근 폴더 / 직접 입력) */
    private static final class Choice {
        final String label, cwd, sid;
        final boolean live, custom, broadcast;
        Choice(String label, String cwd, String sid, boolean live, boolean custom) {
            this(label, cwd, sid, live, custom, false);
        }
        Choice(String label, String cwd, String sid, boolean live, boolean custom, boolean broadcast) {
            this.label = label; this.cwd = cwd; this.sid = sid; this.live = live; this.custom = custom;
            this.broadcast = broadcast;
        }
    }

    private static String key(Choice c) {
        return (c.broadcast ? "B" : c.custom ? "C" : c.live ? "L" : "F") + "|" + c.sid + "|" + c.cwd;
    }

    private List<Choice> buildChoices(Commander.Target preset) {
        List<Choice> out = new ArrayList<>();
        for (Commander.Live s : Commander.liveSessions(this)) {
            out.add(new Choice("🟢 " + s.name + " · " + s.project + " (" + s.statusKo() + ")", s.cwd, s.sid, true, false));
        }
        List<Commander.Target> targets = Commander.recentTargets(this);
        if (preset != null) {
            for (int i = 0; i < targets.size(); i++) {
                if (targets.get(i).cwd.equalsIgnoreCase(preset.cwd)) { targets.remove(i); break; }
            }
            targets.add(0, preset);
        }
        for (Commander.Target t : targets) {
            out.add(new Choice("📁 " + t.project + "  (" + t.cwd + ")", t.cwd, t.sid, false, false));
        }
        out.add(new Choice("📢 열린 모든 클로드 창에 공지 ("
                + Commander.liveSessions(this).size() + "개)", "", "", false, false, true));
        out.add(new Choice("✏ 다른 폴더 직접 입력…", "", "", false, true));
        return out;
    }

    /** 명령 입력 창. preset 이 있으면 그 작업(세션)을 먼저 고름 (그 대화가 PC에서 열려 있으면 그 창으로) */
    private void composeCommand(Commander.Target preset) { composeCommand(preset, false); }

    private void composeCommand(Commander.Target preset, boolean broadcastFirst) {
        if (!Commander.ready(this)) {
            Toast.makeText(this, "먼저 '연결 설정'에서 명령 토픽과 서명 키를 넣어 주세요", Toast.LENGTH_LONG).show();
            return;
        }
        final List<Choice> choices = new ArrayList<>(buildChoices(preset));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(text("보낼 곳", 13, SUB, false), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView liveInfo = text("", 12, SUB, false);
        head.addView(liveInfo);
        box.addView(head);

        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, new ArrayList<>());
        spinner.setAdapter(adapter);
        box.addView(spinner);

        EditText path = new EditText(this);
        path.setHint("예: C:\\Users\\grara\\Desktop\\프로젝트");
        path.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        box.addView(path);

        CheckBox cont = new CheckBox(this);
        cont.setText("이전 대화에 이어서 (같은 세션)");
        cont.setTextColor(TEXT);
        box.addView(cont);

        TextView note = text("", 12, SUB, false);
        note.setPadding(0, dp(4), 0, dp(4));

        Runnable sync = () -> {
            int i = spinner.getSelectedItemPosition();
            Choice ch = (i >= 0 && i < choices.size()) ? choices.get(i) : choices.get(choices.size() - 1);
            path.setVisibility(ch.custom ? View.VISIBLE : View.GONE);
            boolean canResume = !ch.live && !ch.custom && !ch.broadcast && !ch.sid.isEmpty();
            cont.setVisibility(ch.live || ch.broadcast ? View.GONE : View.VISIBLE);
            cont.setEnabled(canResume);
            cont.setChecked(canResume);
            note.setText(ch.broadcast
                    ? "PC에서 열려 있는 모든 클로드 창에 같은 내용이 동시에 전달돼요. 몇 개 창에 들어갔는지 알림이 와요."
                    : ch.live
                    ? "PC에서 열려 있는 그 클로드 창에 바로 전달돼요. 그 창에서 작업하고, 끝나면 결과 알림이 와요."
                    : "PC의 클로드가 이 폴더에서 백그라운드로 '자동' 권한 모드로 실행해요. 끝나면 결과 알림이 와요.");
        };

        // 목록을 다시 그림 (선택은 같은 세션/폴더면 유지)
        Runnable fill = () -> {
            int cur = spinner.getSelectedItemPosition();
            String keep = (cur >= 0 && cur < choices.size()) ? key(choices.get(cur)) : null;
            adapter.clear();
            for (Choice ch : choices) adapter.add(ch.label);
            adapter.notifyDataSetChanged();
            int sel = 0;
            if (keep == null && broadcastFirst) {
                for (int k = 0; k < choices.size(); k++) if (choices.get(k).broadcast) { sel = k; break; }
            } else if (keep != null) {
                for (int k = 0; k < choices.size(); k++) {
                    if (key(choices.get(k)).equalsIgnoreCase(keep)) { sel = k; break; }
                }
            } else if (preset != null) {
                // 알림에서 '이어서 명령'으로 왔고 그 대화가 열려 있으면 그 창을 먼저 고름
                for (int k = 0; k < choices.size(); k++) {
                    Choice ch = choices.get(k);
                    if (ch.live && !preset.sid.isEmpty() && ch.sid.equals(preset.sid)) { sel = k; break; }
                    if (!ch.live && ch.cwd.equalsIgnoreCase(preset.cwd)) { sel = k; break; }
                }
            }
            spinner.setSelection(sel);
            long t = Commander.liveTime(this);
            liveInfo.setText(t == 0 ? "열린 창 목록 받는 중…"
                    : "열린 창 " + Commander.liveSessions(this).size() + "개 · "
                    + new SimpleDateFormat("HH:mm", Locale.KOREA).format(new Date(t * 1000)) + " 기준");
            sync.run();
        };
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { sync.run(); }
            @Override public void onNothingSelected(AdapterView<?> p) {}
        });
        fill.run();

        box.addView(text("명령", 13, SUB, false));
        EditText cmd = new EditText(this);
        cmd.setHint("예: 테스트 돌려보고 실패하면 고쳐줘");
        cmd.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        cmd.setMinLines(3);
        cmd.setGravity(Gravity.TOP);
        cmd.setFilters(new InputFilter[]{new InputFilter.LengthFilter(Commander.MAX_TEXT)});
        box.addView(cmd);
        box.addView(note);

        // 창을 열 때 PC 에 최신 목록을 요청하고, 도착하면 목록 갱신
        ListenService.onSessions = () -> {
            List<Choice> fresh = buildChoices(preset);
            choices.clear();
            choices.addAll(fresh);
            fill.run();
        };
        new Thread(() -> Commander.requestList(this)).start();

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("💬 클로드에게 명령")
                .setView(sv)
                .setPositiveButton("보내기", null)
                .setNeutralButton("목록 새로고침", null)
                .setNegativeButton("취소", null)
                .create();
        dlg.setOnDismissListener(x -> ListenService.onSessions = null);
        dlg.setOnShowListener(x -> {
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                liveInfo.setText("열린 창 목록 받는 중…");
                new Thread(() -> {
                    String err = Commander.requestList(this);
                    if (err != null) h.post(() -> Toast.makeText(this, err, Toast.LENGTH_SHORT).show());
                }).start();
            });
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                int i = spinner.getSelectedItemPosition();
                Choice ch = (i >= 0 && i < choices.size()) ? choices.get(i) : choices.get(choices.size() - 1);
                if (ch.broadcast) {
                    String t = cmd.getText().toString().trim();
                    if (t.isEmpty()) { Toast.makeText(this, "공지 내용을 입력해 주세요", Toast.LENGTH_SHORT).show(); return; }
                    dlg.dismiss();
                    new Thread(() -> {
                        String err = Commander.broadcast(this, t);
                        h.post(() -> Toast.makeText(this, err == null
                                ? "공지를 보냈어요. 전달 결과 알림이 와요." : err, Toast.LENGTH_LONG).show());
                    }).start();
                    return;
                }
                String cwd = ch.custom ? path.getText().toString().trim() : ch.cwd;
                // 열린 창은 항상 그 세션으로 (PC 가 그 창에 전달), 폴더는 체크했을 때만 이어서
                String sid = ch.live ? ch.sid : ((!ch.custom && cont.isChecked()) ? ch.sid : "");
                String text = cmd.getText().toString().trim();
                if (cwd.isEmpty()) { Toast.makeText(this, "작업 폴더를 입력해 주세요", Toast.LENGTH_SHORT).show(); return; }
                if (text.isEmpty()) { Toast.makeText(this, "명령을 입력해 주세요", Toast.LENGTH_SHORT).show(); return; }
                dlg.dismiss();
                new Thread(() -> {
                    String err = Commander.send(this, cwd, sid, text);
                    h.post(() -> Toast.makeText(this, err == null
                            ? "보냈어요. PC가 받으면 📨 알림이 와요." : err, Toast.LENGTH_LONG).show());
                }).start();
            });
        });
        dlg.show();
    }

    private void powerMenu() {
        if (!Commander.ready(this)) {
            Toast.makeText(this, "먼저 '연결 설정'에서 명령 토픽과 서명 키를 넣어 주세요", Toast.LENGTH_LONG).show();
            return;
        }
        new Thread(() -> Commander.requestList(this)).start(); // 최신 PC 주소/작업 중 창 정보
        String[] items = {"⚡ PC 깨우기", "💤 절전 · 5분마다 명령 확인", "💤 절전 · 15분마다 명령 확인 (추천)",
                "💤 절전 · 60분마다 명령 확인", "💤 절전 · 확인 안 함 (키보드/신호로만 깨움)",
                "🖥 화면만 끄기 (PC는 켜 둠)", "🖥 화면 켜기"};
        new AlertDialog.Builder(this)
                .setTitle("⏻ PC 전원")
                .setItems(items, (d, i) -> {
                    if (i == 0) wakePc();
                    else if (i >= 1 && i <= 4) confirmSleep(new int[]{5, 15, 60, 0}[i - 1]);
                    else sendPower(i == 5 ? "screen_off" : "screen_on", 0, "보냈어요");
                })
                .setNegativeButton("닫기", null)
                .show();
    }

    private void confirmSleep(int every) {
        int busy = 0;
        for (Commander.Live s : Commander.liveSessions(this)) if ("busy".equals(s.status)) busy++;
        String msg = (every > 0
                ? "PC가 잠들고, " + every + "분마다 잠깐 깨어나 폰 명령을 확인해요.\n'깨우기'를 누르면 늦어도 " + every
                + "분 안에 켜져요. (PC에 전원 어댑터가 꽂혀 있어야 해요)"
                : "PC가 잠들어요. 예약 깨우기가 없어서, 깨우기 신호가 안 먹히면 PC 앞에서 키보드를 눌러야 해요.")
                + (busy > 0 ? "\n\n⚠ 지금 작업 중인 클로드 창이 " + busy + "개 있어요. 절전 동안 멈춰요." : "");
        new AlertDialog.Builder(this)
                .setTitle("💤 PC를 절전할까요?")
                .setMessage(msg)
                .setPositiveButton("절전", (d, w) -> sendPower("sleep", every, "절전 명령을 보냈어요"))
                .setNegativeButton("취소", null)
                .show();
    }

    private void sendPower(String op, int every, String okText) {
        new Thread(() -> {
            String err = Commander.power(this, op, every);
            h.post(() -> Toast.makeText(this, err == null ? okText : err, Toast.LENGTH_LONG).show());
        }).start();
    }

    /** 즉시 깨우기 신호 + 예약 확인 때 읽을 깨우기 명령 */
    private void wakePc() {
        new Thread(() -> {
            int n = Commander.wakeOnLan(this);
            String err = Commander.power(this, "wake", 0);
            h.post(() -> Toast.makeText(this, err != null ? err
                    : "깨우기를 보냈어요." + (n > 0 ? " 바로 안 켜지면" : "")
                    + " 다음 확인 시간에 켜지고, '켜져 있어요' 알림이 와요.", Toast.LENGTH_LONG).show());
        }).start();
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setMessage("받은 알림 기록을 모두 지울까요?")
                .setPositiveButton("지우기", (d, w) -> { Prefs.clearHistory(this); refreshList(); })
                .setNegativeButton("취소", null)
                .show();
    }
}
