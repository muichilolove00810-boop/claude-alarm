package com.grara.claudealarm;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingDeque;

/**
 * PC 화면 보기/조종.
 * 같은 와이파이: PC(claude_remote.py)의 작은 서버에 직접 요청 → 빠르고 ntfy 한도를 안 씀.
 * 밖에서: ntfy 로 한 장씩 (요청 1개 + 화면 1개 = 무료 한도 2개).
 * 탭 = 클릭, 두 번 탭 = 더블클릭, 길게 = 오른쪽 클릭, 위아래로 끌기 = 스크롤.
 */
public class RemoteActivity extends Activity {
    static volatile RemoteActivity current;

    private final Handler h = new Handler(Looper.getMainLooper());
    private final LinkedBlockingDeque<JSONObject> queue = new LinkedBlockingDeque<>();
    private ScreenView screen;
    private TextView status;
    private Button autoBtn, monBtn, zoomBtn;
    private static final float MAX_ZOOM = 8f;
    private volatile float zoom = 1f;
    private volatile boolean running, auto = true, lanOk;
    private volatile String lanUrl;
    private volatile int mon = 0, mons = 1;
    private Thread worker;
    private long frames, fpsStart;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF1E1E1E);
        root.setFitsSystemWindows(true);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(4), dp(8), dp(4));
        status = new TextView(this);
        status.setTextColor(0xFFCCCCCC);
        status.setTextSize(12);
        top.addView(status, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        monBtn = small("모니터 1", v -> { mon = (mon + 1) % Math.max(1, mons); updateMon(); screen.resetZoom(); requestFrame(); });
        top.addView(monBtn);
        autoBtn = small("⏸ 멈춤", v -> { auto = !auto; autoBtn.setText(auto ? "⏸ 멈춤" : "▶ 자동"); if (auto) requestFrame(); });
        top.addView(autoBtn);
        top.addView(small("🔄", v -> requestFrame()));
        root.addView(top);

        screen = new ScreenView(this);
        root.addView(screen, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        HorizontalScrollView hs = new HorizontalScrollView(this);
        LinearLayout keys = new LinearLayout(this);
        keys.setPadding(dp(4), dp(4), dp(4), dp(4));
        keys.addView(small("🔍＋", v -> screen.zoomStep(1.5f)));
        keys.addView(small("🔍－", v -> screen.zoomStep(1 / 1.5f)));
        zoomBtn = small("맞춤 (1.0배)", v -> screen.resetZoom());
        keys.addView(zoomBtn);
        keys.addView(small("⌨ 글자", v -> typeText()));
        String[][] ks = {{"Enter", "enter"}, {"⌫", "backspace"}, {"Esc", "esc"}, {"Tab", "tab"},
                {"Space", "space"}, {"↑", "up"}, {"↓", "down"}, {"←", "left"}, {"→", "right"},
                {"Win", "win"}, {"Alt+Tab", "alt+tab"}, {"Ctrl+C", "ctrl+c"}, {"Ctrl+V", "ctrl+v"},
                {"Ctrl+Z", "ctrl+z"}, {"Ctrl+S", "ctrl+s"}, {"Win+D", "win+d"}};
        for (String[] k : ks) keys.addView(small(k[0], v -> input(json("a", "key", "key", k[1]))));
        keys.addView(small("스크롤↑", v -> input(json("a", "scroll", "dy", 3))));
        keys.addView(small("스크롤↓", v -> input(json("a", "scroll", "dy", -3))));
        hs.addView(keys);
        root.addView(hs);
        setContentView(root);
        status.setText("PC에 연결하는 중…");
    }

    @Override protected void onResume() {
        super.onResume();
        current = this;
        running = true;
        lanUrl = findLan();
        fpsStart = System.currentTimeMillis();
        frames = 0;
        worker = new Thread(this::loop, "remote");
        worker.start();
        if (lanUrl == null) {
            // PC 주소를 모르면 목록 요청 (PC 가 같은 와이파이 주소를 함께 보내 줌)
            new Thread(() -> Commander.requestList(this)).start();
        }
        requestFrame();
    }

    @Override protected void onPause() {
        super.onPause();
        running = false;
        if (current == this) current = null;
        if (worker != null) worker.interrupt();
    }

    private String findLan() {
        JSONArray a = Prefs.liveSessions(this).optJSONArray("lan");
        return a != null && a.length() > 0 ? "http://" + a.optString(0) + "/r" : null;
    }

    /** ListenService 가 새 세션 목록(같은 와이파이 주소 포함)을 받으면 */
    void onLanInfo() {
        String u = findLan();
        if (u != null && !u.equals(lanUrl)) { lanUrl = u; requestFrame(); }
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private Button small(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setOnClickListener(l);
        return b;
    }

    private static JSONObject json(Object... kv) {
        JSONObject o = new JSONObject();
        try { for (int i = 0; i + 1 < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]); } catch (Exception ignored) {}
        return o;
    }

    private void updateMon() { monBtn.setText("모니터 " + (mon + 1) + "/" + mons); }

    private void requestFrame() { queue.offer(json("type", "frame")); }

    /** 확대한 뒤 더 선명한 화면을 받음 (밖에서는 무료 한도를 아끼려고 자동으로 요청하지 않음) */
    private void sharpen() { if (lanOk) requestFrame(); }

    /** 확대할수록 큰 해상도를 요청 (PC 원래 해상도보다 커지지는 않음) */
    private int wantWidth(int base) { return Math.min(2560, Math.round(base * Math.max(1f, zoom))); }

    private void input(JSONObject in) {
        if (!lanOk && lanUrl == null) {
            Toast.makeText(this, "밖에서는 누를 때마다 무료 알림 한도(하루 250개)를 2개씩 써요", Toast.LENGTH_SHORT).show();
        }
        try { in.put("mon", mon); } catch (Exception ignored) {}
        queue.offerFirst(json("type", "input", "in", in));
    }

    private void typeText() {
        EditText t = new EditText(this);
        t.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        t.setHint("PC에 입력할 글자");
        new AlertDialog.Builder(this).setTitle("⌨ PC에 글자 입력").setView(t)
                .setPositiveButton("입력", (d, w) -> input(json("a", "text", "text", t.getText().toString())))
                .setNeutralButton("입력+Enter", (d, w) -> input(json("a", "text", "text", t.getText().toString() + "\n")))
                .setNegativeButton("취소", null).show();
    }

    /** 요청을 하나씩 처리. 같은 와이파이면 자동 모드에서 화면을 계속 받아 옴 */
    private void loop() {
        while (running) {
            JSONObject req;
            try {
                req = queue.poll(lanOk && auto ? 150 : 60000, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                return;
            }
            if (!running) return;
            if (req == null) {
                if (lanOk && auto) req = json("type", "frame"); else continue;
            }
            // 쌓인 화면 요청은 하나로 합침
            if ("frame".equals(req.optString("type"))) queue.removeIf(r -> "frame".equals(r.optString("type")));
            try {
                req.put("mon", mon);
                req.put("w", wantWidth(Math.min(1600, Math.max(640, getResources().getDisplayMetrics().widthPixels))));
                req.put("q", zoom > 1.3f ? 65 : 50);
            } catch (Exception ignored) {}
            String u = lanUrl;
            if (u != null && lanTry(u, req)) continue;
            if (u != null && lanOk) {
                // 잘 되던 와이파이 연결이 잠깐 끊김 → ntfy 로 넘어가지 말고 다시 시도
                lanOk = false;
                setStatus("같은 와이파이 연결이 끊겨서 다시 시도하는 중…");
                try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
                if (lanTry(u, req)) continue;
            }
            // 같은 와이파이가 아니거나 막혀 있음 → ntfy 로 한 장 (자동 반복 안 함)
            lanOk = false;
            JSONObject n = json("type", "frame".equals(req.optString("type")) ? "screen" : "input",
                    "mon", mon, "w", wantWidth(1024), "q", zoom > 1.3f ? 55 : 45);
            try { if (req.has("in")) n.put("in", req.getJSONObject("in")); } catch (Exception ignored) {}
            setStatus("밖에서 연결 (ntfy) · 화면 받는 중… 한 번에 무료 한도 2개 사용"
                    + (u != null ? "\n같은 와이파이인데 안 되면 PC에서 '원격화면 허용' 파일을 실행해 주세요" : ""));
            String err = Commander.remoteViaNtfy(this, n);
            if (err != null) setStatus("요청 실패: " + err);
        }
    }

    private boolean lanTry(String u, JSONObject req) {
        HttpURLConnection c = null;
        try {
            byte[] body = Commander.envelope(this, req).getBytes(StandardCharsets.UTF_8);
            c = (HttpURLConnection) new URL(u).openConnection();
            c.setConnectTimeout(lanOk ? 3000 : 1500);
            c.setReadTimeout(8000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = c.getOutputStream()) { os.write(body); }
            if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
            JSONObject info = new JSONObject(c.getHeaderField("X-Info") == null ? "{}" : c.getHeaderField("X-Info"));
            byte[] blob;
            try (InputStream in = c.getInputStream()) { blob = readAll(in); }
            showFrame(RemoteCrypto.decrypt(Prefs.secret(this), blob), info, true);
            lanOk = true;
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[32768];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toByteArray();
    }

    /** ntfy 로 온 화면 (ListenService 가 내려받아 복호화한 것) */
    static void onNtfyFrame(Context c, byte[] jpg, JSONObject info) {
        RemoteActivity a = current;
        if (a != null) a.showFrame(jpg, info, false);
    }

    private void showFrame(byte[] jpg, JSONObject info, boolean lan) {
        Bitmap bm = BitmapFactory.decodeByteArray(jpg, 0, jpg.length);
        if (bm == null) return;
        frames++;
        long now = System.currentTimeMillis();
        double fps = frames * 1000.0 / Math.max(1, now - fpsStart);
        if (now - fpsStart > 5000) { fpsStart = now; frames = 0; }
        String time = new SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(new Date());
        h.post(() -> {
            mons = Math.max(1, info.optInt("mons", 1));
            mon = info.optInt("mon", mon);
            updateMon();
            screen.setBitmap(bm);
            String sec = info.optString("secure");
            String secMsg = sec.equals("uac") ? "\n⚠ PC에 관리자 확인 창(UAC)이 떠 있어요 · 보안 화면이라 폰에서 안 보이고 못 눌러요 (알림에서 '창 닫기'는 가능)"
                    : sec.equals("locked") ? "\n🔒 PC가 잠겨 있어요 · 잠금 화면은 보안상 원격으로 풀 수 없어요" : "";
            status.setText((lan ? String.format(Locale.KOREA, "🟢 같은 와이파이 · %.1f장/초", fps)
                    : "🟠 밖에서 (ntfy) · 누를 때마다 한 장") + " · " + time
                    + " · 탭=클릭, 두 번=더블, 길게=오른쪽, 두 손가락=확대" + secMsg);
        });
    }

    private void setStatus(String s) { h.post(() -> status.setText(s)); }

    /** 화면을 그리고, 터치를 PC 좌표(0~1)로 바꿔 보냄 */
    private class ScreenView extends View {
        private Bitmap bm;
        private final RectF dst = new RectF();
        private final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final GestureDetector gd;
        private final ScaleGestureDetector sd;
        private float scrollAcc;
        private float panX, panY;       // 확대했을 때 가운데에서 밀어 놓은 거리
        private float lastFx, lastFy;   // 두 손가락 가운데 (확대하면서 옮기기)
        private boolean multi;          // 이번 터치에 손가락이 두 개 이상 닿았음 → 클릭/스크롤 안 함

        ScreenView(Context c) {
            super(c);
            setBackgroundColor(Color.BLACK);
            sd = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScaleBegin(ScaleGestureDetector d) {
                    lastFx = d.getFocusX();
                    lastFy = d.getFocusY();
                    return true;
                }
                @Override public boolean onScale(ScaleGestureDetector d) {
                    panX += d.getFocusX() - lastFx;
                    panY += d.getFocusY() - lastFy;
                    lastFx = d.getFocusX();
                    lastFy = d.getFocusY();
                    zoomTo(zoom * d.getScaleFactor(), lastFx, lastFy);
                    return true;
                }
                @Override public void onScaleEnd(ScaleGestureDetector d) { sharpen(); }
            });
            sd.setQuickScaleEnabled(false); // 두 번 탭 = 더블클릭 이라서
            gd = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDown(MotionEvent e) { scrollAcc = 0; return true; }
                @Override public boolean onSingleTapConfirmed(MotionEvent e) { if (!multi) send("click", e); return true; }
                @Override public boolean onDoubleTap(MotionEvent e) { if (!multi) send("dclick", e); return true; }
                @Override public void onLongPress(MotionEvent e) { if (!multi) send("rclick", e); }
                @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                    if (multi) return true;
                    if (zoom > 1.01f) {   // 확대 중에는 한 손가락 끌기 = 화면 옮기기
                        panX -= dx;
                        panY -= dy;
                        layoutImage();
                        invalidate();
                        return true;
                    }
                    scrollAcc += dy;
                    if (Math.abs(scrollAcc) > dp(40)) {
                        int notches = scrollAcc > 0 ? -1 : 1; // 손가락을 올리면 아래로
                        scrollAcc = 0;
                        JSONObject in = norm(e2);
                        if (in != null) {
                            try { in.put("a", "scroll"); in.put("dy", notches * 2); } catch (Exception ignored) {}
                            input(in);
                        }
                    }
                    return true;
                }
            });
        }

        void setBitmap(Bitmap b) {
            bm = b;
            layoutImage();
            invalidate();
        }

        /** (fx, fy) 자리를 고정한 채로 확대 배율을 바꿈 */
        void zoomTo(float z, float fx, float fy) {
            z = Math.max(1f, Math.min(MAX_ZOOM, z));
            layoutImage();
            if (dst.width() > 0) {
                float k = z / zoom;
                float left = fx - (fx - dst.left) * k, top = fy - (fy - dst.top) * k;
                float w = dst.width() * k, hh = dst.height() * k;
                panX = left - (getWidth() - w) / 2;
                panY = top - (getHeight() - hh) / 2;
            }
            zoom = z;
            layoutImage();
            invalidate();
            if (zoomBtn != null) zoomBtn.setText(String.format(Locale.KOREA, "맞춤 (%.1f배)", zoom));
        }

        void zoomStep(float factor) {
            zoomTo(zoom * factor, getWidth() / 2f, getHeight() / 2f);
            sharpen();
        }

        void resetZoom() {
            panX = panY = 0;
            zoomTo(1f, getWidth() / 2f, getHeight() / 2f);
        }

        /** 그림이 놓일 자리 계산. 화면 밖으로 너무 밀리지 않게 제한 */
        private void layoutImage() {
            if (bm == null || getWidth() == 0 || getHeight() == 0) return;
            float s = Math.min(getWidth() / (float) bm.getWidth(), getHeight() / (float) bm.getHeight()) * zoom;
            float w = bm.getWidth() * s, hh = bm.getHeight() * s;
            float mx = Math.max(0, (w - getWidth()) / 2), my = Math.max(0, (hh - getHeight()) / 2);
            panX = Math.max(-mx, Math.min(mx, panX));
            panY = Math.max(-my, Math.min(my, panY));
            float left = (getWidth() - w) / 2 + panX, top = (getHeight() - hh) / 2 + panY;
            dst.set(left, top, left + w, top + hh);
        }

        private JSONObject norm(MotionEvent e) {
            if (bm == null || dst.width() <= 0) return null;
            float x = (e.getX() - dst.left) / dst.width(), y = (e.getY() - dst.top) / dst.height();
            if (x < 0 || x > 1 || y < 0 || y > 1) return null;
            return json("x", (double) x, "y", (double) y);
        }

        private void send(String act, MotionEvent e) {
            JSONObject in = norm(e);
            if (in == null) return;
            try { in.put("a", act); } catch (Exception ignored) {}
            input(in);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) multi = false;
            sd.onTouchEvent(e);
            if (e.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN && !multi) {
                multi = true;
                // 길게 누르기/탭 판정을 취소
                MotionEvent cancel = MotionEvent.obtain(e);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                gd.onTouchEvent(cancel);
                cancel.recycle();
            }
            if (!multi) gd.onTouchEvent(e);
            return true;
        }

        @Override protected void onDraw(Canvas c) {
            if (bm == null) return;
            layoutImage();
            c.drawBitmap(bm, null, dst, p);
        }
    }
}
