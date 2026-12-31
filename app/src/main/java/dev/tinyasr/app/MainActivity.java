package dev.tinyasr.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.util.Log;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class MainActivity extends Activity {

    private static final String TAG = "tinyasr";

    private static final int REQ_PICK = 1001;
    private static final int REQ_MIC = 1002;
    private static final int REQ_MIC_LIVE = 1005;
    private static final int REQ_IMPORT = 1003;
    private static final int REQ_SAVE = 1004;

    private static final String AUTO = "auto (detect)";
    private static final String AUTO_CODE = "auto";

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final WavRecorder recorder = new WavRecorder();
    private final MicCapture mic = new MicCapture();
    private final List<File> packFiles = new ArrayList<>();

    private View rootScroll;
    private View contentColumn;
    private View statusDot;
    private View crashCard;
    private TextView crashSummary;
    private Button copyCrashBtn;
    private Button dismissCrashBtn;
    private TextView engineBadge;
    private TextView vadBadge;
    private TextView packBadge;
    private TextView wordCountView;
    private Spinner packView;
    private Spinner langView;
    private Button pickView;
    private Button recView;
    private Button liveView;
    private Button importView;
    private Button saveView;
    private Button shareView;
    private Button copyView;
    private Button sttView;
    private Button removeView;
    private Button logView;
    private Button enableView;
    private ProgressBar progress;
    private TextView statusView;
    private TextView outView;
    private TextView partialView;
    private TextView metaView;
    private TextView hintView;

    private volatile boolean live;
    private volatile long liveSession;
    private final StringBuilder liveCommitted = new StringBuilder();
    private final AtomicInteger liveQueued = new AtomicInteger();

    private Prefs prefs;
    private String lastCrashTrace;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Set content BEFORE touching WindowInsetsController (calling it before
        // setContentView crashes or corrupts DecorView on Android 15 / One UI 7).
        setContentView(R.layout.activity_main);
        configureAmoledEdgeToEdge();

        prefs = new Prefs(this);

        rootScroll = findViewById(R.id.rootScroll);
        contentColumn = findViewById(R.id.contentColumn);
        statusDot = findViewById(R.id.statusDot);
        crashCard = findViewById(R.id.crashCard);
        crashSummary = findViewById(R.id.crashSummary);
        copyCrashBtn = findViewById(R.id.copyCrashBtn);
        dismissCrashBtn = findViewById(R.id.dismissCrashBtn);
        engineBadge = findViewById(R.id.engineBadge);
        vadBadge = findViewById(R.id.vadBadge);
        packBadge = findViewById(R.id.packBadge);
        wordCountView = findViewById(R.id.wordCount);
        packView = findViewById(R.id.pack);
        langView = findViewById(R.id.lang);
        pickView = findViewById(R.id.pick);
        recView = findViewById(R.id.rec);
        liveView = findViewById(R.id.live);
        importView = findViewById(R.id.importBtn);
        saveView = findViewById(R.id.saveBtn);
        shareView = findViewById(R.id.shareBtn);
        copyView = findViewById(R.id.copy);
        sttView = findViewById(R.id.sttBtn);
        removeView = findViewById(R.id.removeBtn);
        logView = findViewById(R.id.logBtn);
        enableView = findViewById(R.id.enableBtn);
        progress = findViewById(R.id.prog);
        statusView = findViewById(R.id.status);
        outView = findViewById(R.id.out);
        partialView = findViewById(R.id.partial);
        metaView = findViewById(R.id.meta);
        hintView = findViewById(R.id.hint);
        requireViews();
        applySystemInsets();

        showLastCrashIfPresent();

        String last = prefs.lastText();
        outView.setText(last.isEmpty() ? getString(R.string.empty_state) : last);
        metaView.setText(prefs.lastMeta());
        updateWordCount();

        String inflight = prefs.takeInflight();
        if (inflight != null) {
            int crashes = prefs.bumpCrash(inflight);
            prefs.setSafeMode(crashes >= 2);
            ModelStore.log(this, "previous run died during: " + inflight);
        }

        pickView.setOnClickListener(v -> pickAudio());
        recView.setOnClickListener(v -> toggleRecording());
        liveView.setOnClickListener(v -> toggleLive());
        importView.setOnClickListener(v -> importModels());
        saveView.setOnClickListener(v -> saveText());
        shareView.setOnClickListener(v -> shareText());
        copyView.setOnClickListener(v -> copyResult());
        logView.setOnClickListener(v -> copyLog());
        removeView.setOnClickListener(v -> confirmRemoveModels());
        enableView.setOnClickListener(v -> enableModels());
        sttView.setOnClickListener(v -> openSttSettings());
        copyCrashBtn.setOnClickListener(v -> copyCrashTrace());
        dismissCrashBtn.setOnClickListener(v -> {
            TinyAsrApp.clearLastCrash(this);
            lastCrashTrace = null;
            crashCard.setVisibility(View.GONE);
        });

        packView.setOnItemSelectedListener(new SimpleItemSelected() {
            @Override
            public void onItemSelected(int position) {
                if (position >= 0 && position < packFiles.size()) {
                    showLanguagesFor(packFiles.get(position));
                }
            }
        });

        hintView.setMovementMethod(LinkMovementMethod.getInstance());

        if (prefs.safeMode()) {
            statusView.setText(R.string.safe_mode_status);
            enableView.setVisibility(View.VISIBLE);
        } else if (prefs.lastCrash() != null) {
            statusView.setText(getString(R.string.crashed_before, prefs.lastCrash()));
        }

        updateButtons();
        io.execute(() -> {
            try {
                ModelStore.installBundled(this);
            } catch (Throwable t) {
                Log.e(TAG, "bundled model install failed", t);
            }
            postUi(this::refreshModels);
        });
        handleShareIntent(getIntent());
    }

    /** Safely configures pure AMOLED edge-to-edge bars AFTER setContentView(). */
    private void configureAmoledEdgeToEdge() {
        try {
            Window window = getWindow();
            if (window == null) {
                return;
            }
            window.setDecorFitsSystemWindows(false);
            View decor = window.getDecorView();
            if (decor == null) {
                return;
            }
            applyDarkBarIcons(decor);
            decor.post(() -> {
                if (!isDestroyed()) {
                    applyDarkBarIcons(decor);
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "edge-to-edge setup skipped", t);
        }
    }

    private static void applyDarkBarIcons(View decor) {
        try {
            WindowInsetsController controller = decor.getWindowInsetsController();
            if (controller != null) {
                controller.setSystemBarsAppearance(0,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            }
        } catch (Throwable ignored) {
            // Never crash on vendor WindowInsetsController quirks.
        }
    }

    private void applySystemInsets() {
        final int baseLeft = contentColumn.getPaddingLeft();
        final int baseTop = contentColumn.getPaddingTop();
        final int baseRight = contentColumn.getPaddingRight();
        final int baseBottom = contentColumn.getPaddingBottom();

        rootScroll.setOnApplyWindowInsetsListener((v, windowInsets) -> {
            Insets insets = windowInsets.getInsets(
                    WindowInsets.Type.systemBars()
                            | WindowInsets.Type.displayCutout()
                            | WindowInsets.Type.ime());
            contentColumn.setPadding(
                    baseLeft + insets.left,
                    baseTop + insets.top,
                    baseRight + insets.right,
                    baseBottom + insets.bottom);
            return WindowInsets.CONSUMED;
        });
        rootScroll.requestApplyInsets();
    }

    private void showLastCrashIfPresent() {
        lastCrashTrace = TinyAsrApp.readLastCrash(this);
        if (lastCrashTrace != null && !lastCrashTrace.trim().isEmpty()) {
            crashSummary.setText(lastCrashTrace.trim());
            crashCard.setVisibility(View.VISIBLE);
        } else {
            crashCard.setVisibility(View.GONE);
        }
    }

    private void copyCrashTrace() {
        if (lastCrashTrace == null || lastCrashTrace.isEmpty()) {
            return;
        }
        if (copyToClipboard("tinyasr crash", lastCrashTrace)) {
            toast(R.string.crash_copied);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShareIntent(intent);
    }

    // --- model management ----------------------------------------------------

    private void refreshModels() {
        File previousSelection = selectedPack();
        String previousName = previousSelection == null ? null : previousSelection.getName();

        List<File> packs = ModelStore.packs(this);
        packFiles.clear();
        packFiles.addAll(packs);

        List<String> labels = new ArrayList<>();
        int restoreIndex = 0;
        for (int i = 0; i < packs.size(); i++) {
            File f = packs.get(i);
            labels.add(f.getName() + "  (" + String.format(Locale.US, "%.1f MB", f.length() / 1048576.0) + ")");
            if (previousName != null && previousName.equals(f.getName())) {
                restoreIndex = i;
            }
        }
        packView.setAdapter(makeSpinnerAdapter(labels));
        if (!packs.isEmpty()) {
            packView.setSelection(restoreIndex);
        }

        boolean engineReady = TinyAsr.isAvailable();
        boolean vadReady = ModelStore.hasVad(this);
        updateStatusBadges(engineReady, vadReady, packs.size());

        if (packs.isEmpty()) {
            langView.setAdapter(makeSpinnerAdapter(new ArrayList<>()));
            statusView.setText(vadReady ? R.string.status_no_packs : R.string.status_no_models);
            updateButtons();
            return;
        }
        showLanguagesFor(packs.get(restoreIndex));
        if (!vadReady) {
            statusView.setText(R.string.status_no_vad);
        } else if (!engineReady) {
            statusView.setText(R.string.status_engine_missing);
        } else {
            statusView.setText(ModelStore.describe(this));
        }
        updateButtons();
    }

    private void updateStatusBadges(boolean engineReady, boolean vadReady, int packCount) {
        engineBadge.setText(engineReady ? R.string.badge_engine_ok : R.string.badge_engine_missing);
        engineBadge.setBackgroundResource(engineReady ? R.drawable.bg_pill_ok : R.drawable.bg_pill_warn);
        engineBadge.setTextColor(getColor(engineReady ? R.color.accent_live : R.color.accent_warn));

        vadBadge.setText(vadReady ? R.string.badge_vad_ok : R.string.badge_vad_missing);
        vadBadge.setBackgroundResource(vadReady ? R.drawable.bg_pill_ok : R.drawable.bg_pill_warn);
        vadBadge.setTextColor(getColor(vadReady ? R.color.accent_live : R.color.accent_warn));

        if (packCount == 0) {
            packBadge.setText(R.string.badge_packs_none);
            packBadge.setBackgroundResource(R.drawable.bg_pill_neutral);
            packBadge.setTextColor(getColor(R.color.on_surface_muted));
        } else {
            packBadge.setText(getResources().getQuantityString(
                    R.plurals.badge_packs_count, packCount, packCount));
            packBadge.setBackgroundResource(R.drawable.bg_pill_brand);
            packBadge.setTextColor(getColor(R.color.brand_bright));
        }

        int dotColor;
        if (recorder.isRecording()) {
            dotColor = getColor(R.color.accent_record);
        } else if (live || (engineReady && vadReady && packCount > 0)) {
            dotColor = getColor(R.color.accent_live);
        } else {
            dotColor = getColor(R.color.accent_warn);
        }
        statusDot.setBackgroundTintList(ColorStateList.valueOf(dotColor));
    }

    private void updateWordCount() {
        if (hasNoResult()) {
            wordCountView.setVisibility(View.GONE);
            return;
        }
        String text = outView.getText().toString().trim();
        int count = text.isEmpty() ? 0 : text.split("\\s+").length;
        if (count == 0) {
            wordCountView.setVisibility(View.GONE);
        } else {
            wordCountView.setText(getResources().getQuantityString(R.plurals.word_count, count, count));
            wordCountView.setVisibility(View.VISIBLE);
        }
    }

    private ArrayAdapter<String> makeSpinnerAdapter(List<String> items) {
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, R.layout.item_spinner, items);
        adapter.setDropDownViewResource(R.layout.item_spinner_dropdown);
        return adapter;
    }

    private void showLanguagesFor(File pack) {
        if (pack == null) {
            return;
        }
        List<String> codes = new ArrayList<>();
        String cached = prefs.langsFor(pack);
        if (!cached.isEmpty()) {
            for (String c : cached.split(",")) {
                if (!c.isEmpty() && !codes.contains(c)) {
                    codes.add(c);
                }
            }
        }
        if (codes.isEmpty()) {
            for (String c : ModelStore.readLanguages(pack)) {
                if (!c.isEmpty() && !codes.contains(c)) {
                    codes.add(c);
                }
            }
        }
        if (codes.isEmpty()) {
            String stem = pack.getName();
            int dot = stem.lastIndexOf('.');
            if (dot > 0) {
                stem = stem.substring(0, dot);
            }
            for (String token : stem.split("[-_,]")) {
                String t = token.trim().toLowerCase(Locale.ROOT);
                if (t.length() >= 2 && t.length() <= 3 && !codes.contains(t)) {
                    codes.add(t);
                }
            }
        }
        if (codes.isEmpty()) {
            codes.add("en");
        }
        codes.add(0, AUTO);
        langView.setAdapter(makeSpinnerAdapter(codes));

        String cachedLang = prefs.choiceFor(pack);
        if (cachedLang != null) {
            for (int i = 0; i < codes.size(); i++) {
                if (codes.get(i).equalsIgnoreCase(cachedLang)) {
                    langView.setSelection(i);
                    return;
                }
            }
        }
        if (codes.size() > 1) {
            langView.setSelection(1);
        }
    }

    private void confirmRemoveModels() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.remove_models)
                .setMessage(R.string.remove_models_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.remove, (d, w) -> {
                    Engine.get().unload(null);
                    ModelStore.clear(this);
                    prefs.clearCrashState();
                    enableView.setVisibility(View.GONE);
                    refreshModels();
                    toast(R.string.models_removed);
                })
                .show();
    }

    private void enableModels() {
        prefs.clearCrashState();
        enableView.setVisibility(View.GONE);
        statusView.setText(R.string.models_enabled);
        updateButtons();
    }

    private void importModels() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(intent, REQ_IMPORT);
        } catch (Throwable t) {
            fail(messageOf(t));
        }
    }

    private void importUris(List<Uri> uris) {
        if (uris.isEmpty()) {
            return;
        }
        setBusy(true, getString(R.string.importing, uris.size()));
        io.execute(() -> {
            int ok = 0;
            String lastImported = null;
            String error = null;
            for (Uri uri : uris) {
                try {
                    File f = ModelStore.importUri(this, uri);
                    lastImported = f.getName();
                    ModelStore.log(this, "imported " + f.getName() + " " + f.length());
                    ok++;
                } catch (Throwable t) {
                    Log.e(TAG, "import failed: " + uri, t);
                    error = messageOf(t);
                    ModelStore.log(this, "import failed: " + error);
                }
            }
            final int imported = ok;
            final String name = lastImported;
            final String err = error;
            postUi(() -> {
                refreshModels();
                String summary;
                if (imported > 0 && err == null) {
                    summary = getString(R.string.imported, imported)
                            + (imported == 1 && name != null ? " · " + name : "");
                } else if (imported > 0) {
                    summary = getString(R.string.imported, imported) + " · " + err;
                } else {
                    summary = getString(R.string.error_prefix, err == null ? "import failed" : err);
                }
                setBusy(false, summary);
                Toast.makeText(this, summary, err != null ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
            });
        });
    }

    // --- audio in ------------------------------------------------------------

    private void pickAudio() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("audio/*");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(intent, REQ_PICK);
        } catch (Throwable t) {
            fail(messageOf(t));
        }
    }

    private void toggleRecording() {
        if (recorder.isRecording()) {
            File wav = recorder.stop();
            updateButtons();
            if (wav != null && wav.length() > 44) {
                transcribe(wav);
            } else {
                setBusy(false, getString(R.string.recording_empty));
            }
            return;
        }
        if (!hasMic(this)) {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        startRecording();
    }

    private void startRecording() {
        try {
            recorder.start(new File(getCacheDir(), "rec.wav"));
            outView.setText("");
            partialView.setText("");
            metaView.setText("");
            updateWordCount();
            statusView.setText(R.string.recording);
            updateButtons();
        } catch (Throwable t) {
            Log.e(TAG, "record failed", t);
            fail(messageOf(t));
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        boolean granted = grantResults.length > 0
                && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
        if (requestCode == REQ_MIC_LIVE) {
            if (granted) {
                startLive();
            } else {
                fail(getString(R.string.mic_denied));
            }
            return;
        }
        if (requestCode == REQ_MIC) {
            if (granted) {
                startRecording();
            } else {
                fail(getString(R.string.mic_denied));
            }
        }
    }

    // --- live streaming ------------------------------------------------------

    private void toggleLive() {
        if (live) {
            stopLive(true);
            return;
        }
        if (!hasMic(this)) {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_MIC_LIVE);
            return;
        }
        startLive();
    }

    private void startLive() {
        if (!TinyAsr.isAvailable()) {
            fail(TinyAsr.unavailableReason());
            return;
        }
        final File pack = selectedPack();
        if (pack == null || prefs.safeMode()) {
            fail(getString(prefs.safeMode() ? R.string.err_safe_mode : R.string.err_no_pack));
            return;
        }
        outView.setText("");
        partialView.setText("");
        updateWordCount();
        liveCommitted.setLength(0);
        live = true;
        setBusy(true, getString(R.string.live_starting));
        final String wanted = selectedLang();

        Engine.get().submit(pack.getAbsolutePath(), h -> {
            final String langs = recognizeLangs(wanted, h.langs());
            persistLang(pack, wanted, h.langs());
            TinyAsr.nativePinFast();
            liveSession = TinyAsr.nativeSessionNew(h.models(), langs,
                    AUTO_CODE.equals(wanted) ? null : wanted, 0);
            if (liveSession == 0) {
                live = false;
                throw new IllegalStateException(getString(R.string.err_session));
            }
            postUi(() -> {
                if (!live) {
                    return;
                }
                statusView.setText(getString(R.string.live_running,
                        AUTO_CODE.equals(wanted) ? getString(R.string.live_detecting) : wanted));
                updateLiveText();
                try {
                    mic.start(this::onLiveChunk);
                } catch (Throwable t) {
                    Log.e(TAG, "mic failed", t);
                    fail(messageOf(t));
                    stopLive(true);
                }
                updateButtons();
            });
        }, error -> {
            if (!live) {
                return;
            }
            if (error != null) {
                live = false;
                liveSession = 0;
                postUi(() -> {
                    fail(error);
                    updateButtons();
                });
            }
        });
        updateButtons();
    }

    private void onLiveChunk(byte[] pcm, int length, float level) {
        final long session = liveSession;
        if (!live || session == 0) {
            return;
        }
        if (liveQueued.get() > 8) {
            return;
        }
        liveQueued.incrementAndGet();
        final float[] f = Engine.pcm16ToFloat(pcm, length);
        Engine.get().submit(null, h -> {
            if (!live || liveSession != session) {
                return;
            }
            try {
                String json = TinyAsr.nativeSessionPush(session, f, f.length);
                if (json != null && json.length() > 2) {
                    handleEvents(json);
                }
            } finally {
                liveQueued.decrementAndGet();
            }
        }, null);
    }

    private void stopLive(boolean updateUi) {
        final long session = liveSession;
        live = false;
        mic.stop();
        if (session != 0) {
            Engine.get().submit(null, h -> {
                try {
                    String json = TinyAsr.nativeSessionFinish(session);
                    if (json != null && json.length() > 2) {
                        handleEvents(json);
                    }
                } finally {
                    TinyAsr.nativeSessionFree(session);
                }
            }, error -> {
                liveSession = 0;
                if (updateUi) {
                    postUi(() -> {
                        partialView.setText("");
                        onResult(liveCommitted.toString().trim(), getString(R.string.meta_live));
                    });
                }
            });
        } else if (updateUi) {
            partialView.setText("");
            onResult(liveCommitted.toString().trim(), getString(R.string.meta_live));
        }
        if (updateUi) {
            updateButtons();
        }
    }

    private void handleEvents(String json) {
        try {
            final String[] partial = {null};
            final boolean[] changed = {false};
            Transcript.dispatch(json, new Transcript.Sink() {
                @Override
                public void commit(String text) {
                    if (liveCommitted.length() > 0) {
                        liveCommitted.append(' ');
                    }
                    liveCommitted.append(text);
                    changed[0] = true;
                }

                @Override
                public void partial(String text) {
                    partial[0] = text;
                }

                @Override
                public void language(String lang) {
                }
            });
            final String committed = liveCommitted.toString();
            final String tail = partial[0];
            if (changed[0] || tail != null) {
                postUi(() -> {
                    outView.setText(committed.isEmpty() ? getString(R.string.empty_state) : committed);
                    partialView.setText(tail == null ? "" : tail);
                    updateWordCount();
                });
            }
        } catch (Exception e) {
            Log.w(TAG, "bad events: " + json, e);
        }
    }

    private void updateLiveText() {
        outView.setText(liveCommitted.length() == 0
                ? getString(R.string.empty_state) : liveCommitted.toString());
        updateWordCount();
        if (liveCommitted.length() == 0) {
            statusView.setText(R.string.live_silent);
        }
    }

    // --- transcription -------------------------------------------------------

    private File selectedPack() {
        if (packFiles.isEmpty()) {
            return null;
        }
        int pos = Math.max(0, Math.min(packFiles.size() - 1, packView.getSelectedItemPosition()));
        return packFiles.get(pos);
    }

    private String selectedLang() {
        Object item = langView.getSelectedItem();
        String s = item == null ? "en" : String.valueOf(item);
        return AUTO.equals(s) ? AUTO_CODE : s;
    }

    private String recognizeLangs(String wanted, String[] langs) {
        if (AUTO_CODE.equals(wanted)) {
            List<String> all = new ArrayList<>();
            if (langs != null) {
                for (String c : langs) {
                    if (c != null && !c.isEmpty()) {
                        all.add(c);
                    }
                }
            }
            return all.isEmpty() ? AUTO_CODE : TextUtils.join(",", all);
        }
        return wanted;
    }

    private void transcribe(File audio) {
        if (!TinyAsr.isAvailable()) {
            fail(TinyAsr.unavailableReason());
            return;
        }
        if (prefs.safeMode()) {
            fail(getString(R.string.err_safe_mode));
            return;
        }
        final File pack = selectedPack();
        if (pack == null) {
            fail(getString(R.string.err_no_pack));
            return;
        }
        final String wanted = selectedLang();
        setBusy(true, getString(R.string.loading_pack, pack.getName()));
        Engine.get().submit(pack.getAbsolutePath(), h -> {
            final String langs = recognizeLangs(wanted, h.langs());
            persistLang(pack, wanted, h.langs());
            postUi(() -> setBusy(true, getString(R.string.transcribing)));
            markInflight("transcribe " + audio.getName());
            try {
                Transcriber.Result r = Transcriber.transcribe(h.models(), audio, langs);
                String shown = AUTO_CODE.equals(wanted) && r.detectedLang != null ? r.detectedLang : wanted;
                postUi(() -> onResult(r.text, getString(R.string.meta_file,
                        shown, r.decodeMs, r.runMs)));
            } finally {
                clearInflight();
            }
        }, error -> postUi(() -> {
            if (error != null) {
                ModelStore.log(this, "transcribe failed: " + error);
                fail(error);
            } else {
                setBusy(false, null);
            }
        }));
    }

    private void persistLang(File pack, String wanted, String[] langs) {
        prefs.setChoice(pack, wanted);
        if (langs != null) {
            prefs.setLangs(pack, TextUtils.join(",", langs));
        }
    }

    private void onResult(String text, String meta) {
        boolean empty = text == null || text.trim().isEmpty();
        outView.setText(empty ? getString(R.string.empty_state) : text);
        partialView.setText("");
        metaView.setText(meta);
        statusView.setText(empty ? R.string.status_nothing : R.string.status_done);
        updateWordCount();
        prefs.setLastResult(outView.getText().toString(), meta);
        prefs.clearCrashState();
        setBusy(false, null);
    }

    // --- share / view intake -------------------------------------------------

    private void handleShareIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_VIEW.equals(action)) {
            return;
        }
        Uri uri = null;
        try {
            uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
        } catch (Throwable t) {
            Log.w(TAG, "ignoring invalid EXTRA_STREAM", t);
        }
        if (uri == null) {
            uri = intent.getData();
        }
        if (uri == null) {
            return;
        }
        if (ModelStore.looksLikeModel(this, uri, intent.getType())) {
            List<Uri> single = new ArrayList<>();
            single.add(uri);
            importUris(single);
            return;
        }
        final Uri target = uri;
        setBusy(true, getString(R.string.copying_audio));
        io.execute(() -> {
            try {
                File audio = copyToCache(target, "shared.dat");
                postUi(() -> transcribe(audio));
            } catch (Throwable t) {
                Log.e(TAG, "shared audio failed", t);
                postUi(() -> fail(messageOf(t)));
            }
        });
    }

    // --- results -------------------------------------------------------------

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) {
            return;
        }

        if (requestCode == REQ_PICK && data.getData() != null) {
            final Uri uri = data.getData();
            setBusy(true, getString(R.string.copying_audio));
            io.execute(() -> {
                try {
                    File local = copyToCache(uri, "input.dat");
                    postUi(() -> transcribe(local));
                } catch (Throwable t) {
                    Log.e(TAG, "audio import failed", t);
                    postUi(() -> fail(messageOf(t)));
                }
            });
            return;
        }

        if (requestCode == REQ_IMPORT) {
            final List<Uri> uris = new ArrayList<>();
            try {
                ClipData clip = data.getClipData();
                if (clip != null) {
                    for (int i = 0; i < clip.getItemCount(); i++) {
                        Uri u = clip.getItemAt(i).getUri();
                        if (u != null) {
                            uris.add(u);
                        }
                    }
                } else if (data.getData() != null) {
                    uris.add(data.getData());
                }
            } catch (Throwable t) {
                fail(messageOf(t));
                return;
            }
            importUris(uris);
            return;
        }

        if (requestCode == REQ_SAVE && data.getData() != null) {
            final Uri uri = data.getData();
            final String text = outView.getText().toString();
            io.execute(() -> {
                try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                    if (os == null) {
                        throw new IOException("cannot write " + uri);
                    }
                    os.write(text.getBytes(StandardCharsets.UTF_8));
                    postUi(() -> toast(R.string.saved));
                } catch (Throwable t) {
                    Log.e(TAG, "save failed", t);
                    postUi(() -> fail(messageOf(t)));
                }
            });
        }
    }

    private void saveText() {
        if (hasNoResult()) {
            toast(R.string.nothing_to_save);
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("text/plain");
            intent.putExtra(Intent.EXTRA_TITLE, "transcript.txt");
            startActivityForResult(intent, REQ_SAVE);
        } catch (Throwable t) {
            fail(messageOf(t));
        }
    }

    private void shareText() {
        if (hasNoResult()) {
            toast(R.string.nothing_to_share);
            return;
        }
        final String text = outView.getText().toString();
        io.execute(() -> {
            try {
                File f = ShareFiles.newTranscript(this, text);
                final Uri uri = ShareFiles.shareUri(this, f);
                postUi(() -> {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("text/plain");
                    send.putExtra(Intent.EXTRA_TEXT, text);
                    if (uri != null) {
                        send.putExtra(Intent.EXTRA_STREAM, uri);
                        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    }
                    startActivity(Intent.createChooser(send, getString(R.string.share_transcript)));
                });
            } catch (Throwable t) {
                Log.e(TAG, "share failed", t);
                postUi(() -> fail(messageOf(t)));
            }
        });
    }

    private void copyResult() {
        if (hasNoResult()) {
            return;
        }
        if (copyToClipboard("transcript", outView.getText())) {
            toast(R.string.copied);
        }
    }

    private void copyLog() {
        String log = ModelStore.readLog(this);
        if (copyToClipboard("tinyasr log", log.isEmpty() ? "(empty)" : log)) {
            toast(R.string.log_copied);
        }
    }

    private boolean copyToClipboard(String label, CharSequence text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            return false;
        }
        cm.setPrimaryClip(ClipData.newPlainText(label, text));
        return true;
    }

    private void openSttSettings() {
        Intent intent = new Intent(Settings.ACTION_VOICE_INPUT_SETTINGS);
        try {
            startActivity(intent);
            toast(R.string.stt_hint);
        } catch (ActivityNotFoundException e) {
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
                toast(R.string.stt_hint);
            } catch (Throwable t2) {
                fail(getString(R.string.stt_manual));
            }
        }
    }

    // --- helpers -------------------------------------------------------------

    private void postUi(Runnable r) {
        ui.post(() -> {
            if (!isDestroyed() && !isFinishing()) {
                r.run();
            }
        });
    }

    private void requireViews() {
        List<String> missing = new ArrayList<>();
        check(missing, rootScroll, "rootScroll");
        check(missing, contentColumn, "contentColumn");
        check(missing, statusDot, "statusDot");
        check(missing, crashCard, "crashCard");
        check(missing, crashSummary, "crashSummary");
        check(missing, copyCrashBtn, "copyCrashBtn");
        check(missing, dismissCrashBtn, "dismissCrashBtn");
        check(missing, engineBadge, "engineBadge");
        check(missing, vadBadge, "vadBadge");
        check(missing, packBadge, "packBadge");
        check(missing, wordCountView, "wordCount");
        check(missing, packView, "pack");
        check(missing, langView, "lang");
        check(missing, pickView, "pick");
        check(missing, recView, "rec");
        check(missing, liveView, "live");
        check(missing, importView, "importBtn");
        check(missing, saveView, "saveBtn");
        check(missing, shareView, "shareBtn");
        check(missing, copyView, "copy");
        check(missing, sttView, "sttBtn");
        check(missing, removeView, "removeBtn");
        check(missing, logView, "logBtn");
        check(missing, enableView, "enableBtn");
        check(missing, progress, "prog");
        check(missing, statusView, "status");
        check(missing, outView, "out");
        check(missing, partialView, "partial");
        check(missing, metaView, "meta");
        check(missing, hintView, "hint");
        if (!missing.isEmpty()) {
            String what = "layout is missing views: " + TextUtils.join(", ", missing);
            ModelStore.log(this, what);
            throw new IllegalStateException(what);
        }
    }

    private static void check(List<String> missing, View view, String id) {
        if (view == null) {
            missing.add(id);
        }
    }

    private boolean hasNoResult() {
        String s = outView.getText().toString().trim();
        return s.isEmpty() || s.equals(getString(R.string.empty_state));
    }

    private File copyToCache(Uri uri, String name) throws IOException {
        File local = new File(getCacheDir(), name);
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream os = new FileOutputStream(local)) {
            if (in == null) {
                throw new IOException("cannot open " + uri);
            }
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
            }
        }
        return local;
    }

    private static String messageOf(Throwable t) {
        String m = t.getMessage();
        return m == null || m.isEmpty() ? t.getClass().getSimpleName() : m;
    }

    private static boolean hasMic(Context context) {
        return context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private void setBusy(boolean isBusy, String status) {
        progress.setVisibility(isBusy ? View.VISIBLE : View.GONE);
        importView.setEnabled(!isBusy);
        boolean enabled = !isBusy && !hasNoResult();
        saveView.setEnabled(enabled);
        shareView.setEnabled(enabled);
        copyView.setEnabled(enabled);
        removeView.setEnabled(!isBusy);
        logView.setEnabled(!isBusy);
        sttView.setEnabled(!isBusy);
        if (status != null) {
            statusView.setText(status);
        }
        updateButtons();
    }

    private void updateButtons() {
        boolean engineReady = TinyAsr.isAvailable();
        boolean vadReady = ModelStore.hasVad(this);
        boolean canStart = engineReady && !prefs.safeMode() && !packFiles.isEmpty()
                && vadReady && !recorder.isRecording() && !live;
        boolean isRecording = recorder.isRecording();

        pickView.setEnabled(canStart && progress.getVisibility() != View.VISIBLE);

        recView.setEnabled(canStart || isRecording);
        recView.setText(isRecording ? R.string.stop_recording : R.string.record);
        recView.setBackgroundResource(isRecording
                ? R.drawable.bg_btn_danger : R.drawable.bg_btn_secondary);

        liveView.setEnabled(live || canStart);
        liveView.setText(live ? R.string.stop_live : R.string.live);
        liveView.setBackgroundResource(live
                ? R.drawable.bg_btn_live_active : R.drawable.bg_btn_secondary);

        enableView.setVisibility(prefs.safeMode() ? View.VISIBLE : View.GONE);
        updateStatusBadges(engineReady, vadReady, packFiles.size());
    }

    private void fail(String message) {
        String safe = message == null ? "" : message;
        setBusy(false, getString(R.string.error_prefix, safe));
        Toast.makeText(this, safe, Toast.LENGTH_LONG).show();
    }

    private void toast(int res) {
        Toast.makeText(this, res, Toast.LENGTH_SHORT).show();
    }

    private void markInflight(String what) {
        prefs.markInflight(what);
    }

    private void clearInflight() {
        prefs.clearInflight();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (recorder.isRecording()) {
            recorder.stop();
        }
        if (live) {
            stopLive(false);
        }
        Engine.get().unload(null);
        io.shutdownNow();
    }

    private abstract static class SimpleItemSelected implements android.widget.AdapterView.OnItemSelectedListener {
        @Override
        public void onNothingSelected(android.widget.AdapterView<?> parent) {
        }

        @Override
        public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
            onItemSelected(position);
        }

        public abstract void onItemSelected(int position);
    }
}
