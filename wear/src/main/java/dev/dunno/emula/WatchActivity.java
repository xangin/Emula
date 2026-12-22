package dev.dunno.emula;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.nfc.NfcAdapter;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;

import androidx.core.splashscreen.SplashScreen;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import java.util.concurrent.atomic.AtomicBoolean;

/** Manual cards: tap to toggle emulation, hold to edit, swipe left to delete. */
public final class WatchActivity extends Activity {
    private enum Screen { CARDS, EDITOR, DELETE, SETTINGS, SCHEDULE, CLOCK, SETUP, DIAGNOSTICS, RECEIVE, SEND_REPORT }
    private enum Operation { START, STOP, RESTORE, PREPARE_REPORT, OTHER }
    private static final int RECEIVE_PERMISSION = 0x5744;
    private static final int REPORT_PERMISSION = 0x5745;
    private static final long CARD_PROGRESS_DELAY_MS = 300;
    private final Map<String, CardRow> cardRows = new LinkedHashMap<>();
    private LinearLayout listActions;
    private LocalWatchLink receiveLink;
    private String receiveMessage = "";
    private WatchReportLink reportLink;
    private String transferMessage = "";
    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static final int ACCENT = Color.rgb(141, 185, 255);
    private static final int ERROR = Color.rgb(255, 180, 171);
    private final StringBuilder evidence = new StringBuilder();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final OnBackInvokedCallback backCallback = this::navigateBack;
    private NfcAdapter adapter;
    private WatchSessionStore store;
    private WatchNfcSession session;
    private Screen screen = Screen.CARDS;
    private Screen setupParent = Screen.CARDS;
    private String editingId;
    private String deletingId;
    private String nameDraft = "";
    private String uidDraft = "";
    private String message = "";
    private String lastResult = "";
    private String reportText = "";
    private String diagnosticEvidence = "";
    private boolean reportPrepared;
    private String adapterEvidence = "";
    private boolean busy;
    private boolean resumed;
    private boolean coldStart;
    private final SharedPreferences.OnSharedPreferenceChangeListener sessionChanged = (prefs, key) -> {
        if (WatchSessionStore.REVISION.equals(key) && resumed && !busy
                && (screen == Screen.CARDS || screen == Screen.SETTINGS)) render();
    };
    private LinearLayout content;
    private ScrollView scroll;
    private EditText nameInput;
    private EditText uidInput;
    private WatchNfcSession.Pending pending;
    private boolean recovery;
    private String busyCardId;
    private Screen renderedScreen;
    private int cardsScrollY;
    private WatchUiError uiError;
    private Operation errorOperation = Operation.OTHER;
    private Dialog errorDialog;
    private Dialog setupDialog;
    private Dialog rawConsentDialog;
    private boolean permissionPromptShown;
    private boolean reopenSetupPrompt;
    private WatchUiError inlineError;
    private String inlineCardId;
    private View inlineStatus;
    private TextView resultStatus;

    private final Runnable permissionRefresh = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed()) return;
            if (hasPermission()) {
                dismissSetupPrompt();
                if (inlineError == WatchUiError.PERMISSION) inlineError = null;
                if (!busy && (screen == Screen.CARDS || screen == Screen.SETUP)) render();
            } else {
                handler.postDelayed(this, 1000);
            }
        }
    };

    @Override protected void onCreate(Bundle state) {
        SplashScreen.installSplashScreen(this);
        super.onCreate(state);
        coldStart = !STARTED.getAndSet(true);
        store = new WatchSessionStore(this);
        session = new WatchNfcSession(store, new WatchHardwareBackend(this, evidence), Build.FINGERPRINT);
        try { adapter = NfcAdapter.getDefaultAdapter(this); }
        catch (Throwable failure) { adapterEvidence = android.util.Log.getStackTraceString(failure); }
        if (state != null) {
            try { screen = Screen.valueOf(state.getString("screen", Screen.CARDS.name())); }
            catch (IllegalArgumentException ignored) { screen = Screen.CARDS; }
            if (screen == Screen.SETUP) {
                try { setupParent = Screen.valueOf(state.getString("setupParent", Screen.CARDS.name())); }
                catch (IllegalArgumentException ignored) { setupParent = Screen.CARDS; }
            }
            scheduleId = state.getString("scheduleId");
            editingId = state.getString("editingId");
            deletingId = state.getString("deletingId");
            nameDraft = state.getString("nameDraft", "");
            uidDraft = state.getString("uidDraft", "");
            message = state.getString("message", "");
            lastResult = state.getString("lastResult", message);
            reportText = state.getString("reportText", "");
            evidence.append(state.getString("operationEvidence", ""));
            diagnosticEvidence = state.getString("diagnosticEvidence", "");
            cardsScrollY = state.getInt("cardsScrollY", 0);
            permissionPromptShown = state.getBoolean("permissionPromptShown");
            reopenSetupPrompt = state.getBoolean("setupPromptOpen");
            inlineCardId = state.getString("inlineCardId");
            try {
                String savedInline = state.getString("inlineError");
                if (savedInline != null) inlineError = WatchUiError.valueOf(savedInline);
                String savedError = state.getString("uiError");
                if (savedError != null) uiError = WatchUiError.valueOf(savedError);
                errorOperation = Operation.valueOf(state.getString("errorOperation", Operation.OTHER.name()));
            } catch (IllegalArgumentException ignored) { uiError = null; }
        }
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.BLACK));
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        WatchNfcRuntime.WORK.execute(() -> WatchSwitchAlarm.arm(getApplicationContext()));
        WatchSwitchAlarm.prefs(this).registerOnSharedPreferenceChangeListener(scheduleChanged);
        store.preferences.registerOnSharedPreferenceChangeListener(sessionChanged);
        clearResolvedPrerequisite();
        if (coldStart) {
            coldStart = false;
            try {
                if (store.needsStartupRestore()) runTask(() -> {
                    if (!store.needsStartupRestore()) return null;
                    requireNfc();
                    if (verifyScheduledSessionOnReopen()) return null;
                    session.restore();
                    return getString(R.string.restored);
                }, null, Operation.RESTORE);
            } catch (Exception failure) {
                message = getString(R.string.error, describe(failure));
                showFailure(failure, true, Operation.RESTORE, null);
                render();
            }
        } else if (!busy && screen != Screen.EDITOR && screen != Screen.CLOCK) {
            render();
        }
        // Wear OS may resume this Activity before its fullscreen IME commits text.
        // Keep the editor and its InputConnection alive across that transition.
        handler.removeCallbacks(permissionRefresh);
        if (!hasPermission()) handler.postDelayed(permissionRefresh, 1000);
        if (!busy && !hasPermission() && screen == Screen.CARDS && uiError == null
                && (!permissionPromptShown || reopenSetupPrompt)) showSetupPrompt();
    }

    // Keep the scheduled session only when the same-boot, durable record
    // matches the current card and a read-only controller check succeeds.
    // Any uncertainty uses the existing restore path, never a new activation.
    private boolean verifyScheduledSessionOnReopen() throws InterruptedException {
        WatchNfcSession.Pending current = store.load();
        if (current == null) return false;
        SavedCard card = findCard(current.cardId);
        if (card == null) return false;
        try {
            if (!WatchStartupPolicy.mayVerify(current, store.scheduledBoot(), store.bootCount(),
                    Build.FINGERPRINT, !getSystemService(android.app.KeyguardManager.class).isDeviceLocked(),
                    hasRawConsent(), WatchNfcRuntime.path(this) == WatchNfcSession.Path.RAW_UID_ONLY,
                    WatchSwitchAlarm.time(this, current.cardId) != null
                            && WatchSwitchAlarm.repeatDays(this, current.cardId) != 0,
                    RawNciCodec.hex(card.uid))) return false;
            new WatchHardwareBackend(this, evidence).verifyScheduledActive(current, card.uid);
            store.confirmActiveInProcess();
            evidence.append("\nScheduled session verified on reopening; original snapshot retained.\n");
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (Exception failure) {
            evidence.append("\nScheduled session verification failed: ").append(failure).append('\n');
            return false;
        }
    }

    @Override protected void onPause() {
        resumed = false;
        WatchSwitchAlarm.prefs(this).unregisterOnSharedPreferenceChangeListener(scheduleChanged);
        store.preferences.unregisterOnSharedPreferenceChangeListener(sessionChanged);
        cancelReceive();
        cancelReport();
        handler.removeCallbacks(permissionRefresh);
        super.onPause();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(permissionRefresh);
        if (errorDialog != null) errorDialog.dismiss();
        dismissSetupPrompt();
        if (rawConsentDialog != null) rawConsentDialog.dismiss();
        getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("screen", screen.name());
        state.putString("setupParent", setupParent.name());
        state.putString("scheduleId", scheduleId);
        state.putString("editingId", editingId);
        state.putString("deletingId", deletingId);
        state.putString("nameDraft", nameDraft);
        state.putString("uidDraft", uidDraft);
        state.putString("message", message);
        state.putString("lastResult", lastResult);
        state.putString("reportText", reportText);
        state.putString("operationEvidence", evidence.toString());
        state.putString("diagnosticEvidence", diagnosticEvidence);
        state.putInt("cardsScrollY", renderedScreen == Screen.CARDS && scroll != null
                ? scroll.getScrollY() : cardsScrollY);
        state.putBoolean("permissionPromptShown", permissionPromptShown);
        state.putBoolean("setupPromptOpen", setupDialog != null && setupDialog.isShowing());
        state.putString("inlineCardId", inlineCardId);
        if (inlineError != null) state.putString("inlineError", inlineError.name());
        if (uiError != null) state.putString("uiError", uiError.name());
        state.putString("errorOperation", errorOperation.name());
        super.onSaveInstanceState(state);
    }

    private void render() {
        render(false);
    }

    private void render(boolean updateCardSelection) {
        if (renderedScreen == Screen.CARDS && scroll != null) cardsScrollY = scroll.getScrollY();
        int scrollY = scroll != null && renderedScreen == screen ? scroll.getScrollY()
                : screen == Screen.CARDS ? cardsScrollY : 0;
        pending = null;
        recovery = false;
        try {
            pending = store.load();
            recovery = pending != null && (!pending.active || !Build.FINGERPRINT.equals(pending.firmware)
                    || (pending.path == WatchNfcSession.Path.RAW_UID_ONLY
                    && pending.isDue(pending.timerId, SystemClock.elapsedRealtime())));
        } catch (Exception failure) {
            recovery = true;
            message = getString(R.string.error, describe(failure));
            if (screen != Screen.DIAGNOSTICS && screen != Screen.SEND_REPORT) {
                uiError = WatchUiError.RECOVERY;
                errorOperation = Operation.RESTORE;
            }
        }
        if (updateCardSelection && screen == Screen.CARDS && !recovery) {
            for (CardRow row : cardRows.values()) row.updateSelection();
            return;
        }
        cardRows.clear();
        listActions = null;
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(true);
        boolean round = getResources().getConfiguration().isScreenRound();
        int side = round ? 24 : 16;
        boolean cardList = screen == Screen.CARDS;
        if (cardList) side = Math.max(0, Math.min(side,
                (getResources().getConfiguration().screenWidthDp - 3 * 48) / 2));
        scroll.setPadding(dp(side), dp(round ? 24 : 16), dp(side), dp(round ? (cardList ? 44 : 32) : 24));
        scroll.setClipToPadding(false);
        scroll.setFocusable(true);
        scroll.setOnGenericMotionListener((view, event) -> {
            if (event.getAction() != MotionEvent.ACTION_SCROLL) return false;
            float delta = event.getAxisValue(MotionEvent.AXIS_SCROLL);
            if (delta == 0) delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (delta == 0) return false;
            scroll.scrollBy(0, Math.round(-delta * dp(36)));
            return true;
        });
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        content.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        setContentView(scroll);
        WindowInsetsController insets = getWindow().getInsetsController();
        if (insets != null) {
            insets.hide(WindowInsets.Type.systemBars());
            insets.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
        nameInput = null;
        uidInput = null;
        inlineStatus = null;
        resultStatus = null;
        switch (screen) {
            case EDITOR: renderEditor(); break;
            case DELETE: renderDelete(); break;
            case SCHEDULE: renderSchedule(); break;
            case CLOCK: renderClock(); break;
            case SETTINGS: renderSettings(); break;
            case SETUP: renderSetup(); break;
            case DIAGNOSTICS: renderDiagnostics(); break;
            case RECEIVE: renderReceive(); break;
            case SEND_REPORT: renderReportTransfer(); break;
            default: renderCards();
        }
        if (!busy && screen != Screen.CARDS && inlineError != null) renderInlineStatus();
        if (busy && busyCardId == null) addText(getString(R.string.busy), 13, ACCENT);
        else if (!busy && uiError == null && inlineError == null && !message.isEmpty() && screen != Screen.DIAGNOSTICS) {
            resultStatus = addText(message, 13, ACCENT);
            resultStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        }
        renderedScreen = screen;
        ScrollView renderedScroll = scroll;
        View statusToReveal = inlineStatus;
        renderedScroll.post(() -> {
            if (scroll != renderedScroll) return;
            renderedScroll.scrollTo(0, scrollY);
            if (statusToReveal != null) statusToReveal.requestRectangleOnScreen(
                    new Rect(0, 0, statusToReveal.getWidth(), statusToReveal.getHeight()), false);
        });
        if (screen != Screen.EDITOR) scroll.requestFocus();
        if (uiError != null && errorDialog == null && !isFinishing() && !isDestroyed()) showErrorDialog();
    }

    private void renderCards() {
        List<SavedCard> cards = CardStore.getCards(this);
        if (inlineError != null && inlineCardId == null) renderInlineStatus();
        if (cards.isEmpty()) addText(getString(R.string.empty), 16, Color.LTGRAY);
        if (recovery) {
            addText(getString(R.string.recovery), 14, ACCENT);
            button(getString(R.string.restore), this::stopEmulation);
        }
        for (SavedCard card : cards) {
            CardRow row = new CardRow(card);
            content.addView(row.face, buttonLayout());
            cardRows.put(card.id, row);
            if (inlineError != null && card.id.equals(inlineCardId)) renderInlineStatus();
        }
        if (!hasPermission()) button(getString(R.string.setup), () -> navigate(Screen.SETUP));
        listActions = new LinearLayout(this);
        listActions.setGravity(Gravity.CENTER);
        content.addView(listActions, buttonLayout());
        footerAction(R.drawable.ic_add_24, R.string.add_card, () -> openEditor(null));
        footerAction(R.drawable.ic_sync_24, R.string.receive_cards, this::beginReceive);
        footerAction(R.drawable.ic_settings_24, R.string.settings, () -> navigate(Screen.SETTINGS));
    }

    private void footerAction(int icon, int label, Runnable action) {
        ImageButton button = iconButton(icon, getString(label), 0xFF1E2939, action);
        listActions.addView(button, new LinearLayout.LayoutParams(dp(48), dp(48)));
    }

    private ImageButton iconButton(int icon, String description, int background, Runnable action) {
        ImageButton button = new ImageButton(this);
        button.setContentDescription(description);
        button.setImageResource(icon);
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setPadding(0, 0, 0, 0);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(background);
        button.setBackground(new InsetDrawable(ripple(circle), dp(2)));
        button.setEnabled(!busy);
        button.setOnClickListener(v -> { if (!busy) action.run(); });
        return button;
    }

    private final class CardRow {
        final SavedCard card;
        final Button item;
        final WatchCardSwipe face;
        ProgressBar progress;

        CardRow(SavedCard card) {
            this.card = card;
            item = makeButton(getString(R.string.card_label, card.name, Hex.bytes(card.uid)), this::tapCard);
            item.setBackground(ripple(CardPalette.background(card.colorHue, false, 0, 0)));
            face = new WatchCardSwipe(item, () -> confirmDelete(card));
            face.setAlpha(item.getAlpha());
            item.setAlpha(1f);
            item.setMinHeight(dp(64));
            item.setMaxLines(3);
            item.setCompoundDrawablePadding(dp(6));
            item.setOnLongClickListener(view -> {
                if (busy || face.isSliding()) return true;
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                openEditor(card);
                return true;
            });
            item.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                            R.id.action_edit_card, getString(R.string.edit_card)));
                    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                            R.id.action_delete_card, getString(R.string.delete_card)));
                }
                @Override public boolean performAccessibilityAction(View host, int action, Bundle arguments) {
                    if (!busy && action == R.id.action_edit_card) { openEditor(card); return true; }
                    if (!busy && action == R.id.action_delete_card) { confirmDelete(card); return true; }
                    return super.performAccessibilityAction(host, action, arguments);
                }
            });
            updateSelection();
        }

        private void tapCard() {
            if (!face.isSliding()) toggleCard(card);
        }

        void updateSelection() {
            boolean active = !recovery && pending != null && pending.active && card.id.equals(pending.cardId);
            if (active == item.isSelected() && item.getContentDescription() != null) return;
            item.setSelected(active);
            item.setCompoundDrawablesRelativeWithIntrinsicBounds(
                    active ? R.drawable.ic_active_card : 0, 0, 0, 0);
            face.showSelection(active);
            item.setContentDescription(getString(active ? R.string.card_active_accessibility
                    : R.string.card_accessibility, card.name, Hex.bytes(card.uid)));
        }

        void showProgress(Operation requested) {
            progress = new ProgressBar(WatchActivity.this, null, android.R.attr.progressBarStyleHorizontal);
            progress.setIndeterminate(true);
            progress.setIndeterminateTintList(ColorStateList.valueOf(ACCENT));
            progress.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            progress.setTranslationZ(item.getZ() + dp(1));
            FrameLayout.LayoutParams bar = new FrameLayout.LayoutParams(dp(42), dp(3),
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            bar.bottomMargin = dp(5);
            face.addView(progress, bar);
            item.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            item.setStateDescription(getString(requested == Operation.STOP ? R.string.stopping : R.string.starting));
        }

        void hideProgress() {
            if (progress == null) return;
            face.removeView(progress);
            progress = null;
            item.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE);
            item.setStateDescription(null);
        }
    }

    private void setCardActionsEnabled(boolean enabled) {
        for (CardRow row : cardRows.values()) row.face.setCardEnabled(enabled);
        for (int i = 0; i < content.getChildCount(); i++) {
            View child = content.getChildAt(i);
            if (child instanceof Button) child.setEnabled(enabled);
        }
        if (listActions != null) {
            for (int i = 0; i < listActions.getChildCount(); i++) listActions.getChildAt(i).setEnabled(enabled);
        }
    }

    private void renderInlineStatus() {
        LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.VERTICAL);
        content.addView(group, new LinearLayout.LayoutParams(-1, -2));
        TextView reason = addText(group, getString(inlineError == WatchUiError.PERMISSION
                ? R.string.error_permission : R.string.error_nfc_off), 13, ERROR);
        reason.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
        if (inlineError == WatchUiError.PERMISSION) {
            button(group, getString(R.string.setup), () -> navigate(Screen.SETUP));
        } else button(group, getString(R.string.open_nfc_settings), this::openNfcSettings);
        inlineStatus = group;
    }

    private void clearResolvedPrerequisite() {
        if (inlineError == WatchUiError.PERMISSION && hasPermission()) inlineError = null;
        if (inlineError == WatchUiError.NFC_OFF && adapter != null && adapter.isEnabled()) inlineError = null;
        if (hasPermission()) dismissSetupPrompt();
    }

    private void openEditor(SavedCard card) {
        editingId = card == null ? null : card.id;
        nameDraft = card == null ? getString(R.string.new_card_name,
                CardStore.getCards(this).size() + 1) : card.name;
        uidDraft = card == null ? "" : Hex.bytes(card.uid).replace(" ", "");
        navigate(Screen.EDITOR);
    }

    private void renderEditor() {
        nameInput = input(getString(R.string.name), nameDraft, false);
        nameInput.addTextChangedListener(watcher(value -> nameDraft = value));
        uidInput = input(getString(R.string.uid), uidDraft, true);
        uidInput.addTextChangedListener(watcher(value -> uidDraft = value));
        button(getString(R.string.save), this::saveEditor);
        button(getString(R.string.cancel), () -> { hideKeyboard(); navigate(Screen.CARDS); });
    }

    private void saveEditor() {
        if (busy) return;
        byte[] uid = WatchReleasePolicy.parseUid(uidDraft);
        if (uid == null) { uidInput.setError(getString(R.string.uid_error)); return; }
        String id = editingId;
        String name = nameDraft.trim();
        hideKeyboard();
        runTask(() -> {
            SavedCard existing = id == null ? null : requireCard(id);
            stopIfActive(id);
            CardStore.save(this, existing, name, uid);
            WatchCardTileService.refresh(this);
            return getString(R.string.saved);
        }, () -> { editingId = null; screen = Screen.CARDS; });
    }

    private void confirmDelete(SavedCard card) {
        deletingId = card.id;
        navigate(Screen.DELETE);
    }

    private void renderDelete() {
        SavedCard card = findCard(deletingId);
        if (card == null) { screen = Screen.CARDS; renderCards(); return; }
        addText(getString(R.string.delete_title, card.name), 18, Color.WHITE);
        addText(getString(R.string.delete_note), 13, Color.LTGRAY);
        Button remove = button(getString(R.string.delete_card), () -> {
            String id = card.id;
            runTask(() -> {
                stopIfActive(id);
                CardStore.delete(this, id);
                WatchSwitchAlarm.remove(this, id);
                WatchCardTileService.refresh(this);
                return getString(R.string.deleted);
            }, () -> { deletingId = null; editingId = null; screen = Screen.CARDS; });
        });
        remove.setTextColor(Color.rgb(255, 170, 160));
        button(getString(R.string.cancel), () -> navigate(Screen.CARDS));
    }

    private void toggleCard(SavedCard card) {
        if (busy) return;
        boolean[] consentRequired = {false};
        busyCardId = card.id;
        Operation requested = pending != null && pending.cardId.equals(card.id)
                ? Operation.STOP : Operation.START;
        runTask(() -> {
            WatchNfcSession.Pending current = store.load();
            if (requested == Operation.STOP) {
                if (current == null || !current.cardId.equals(card.id)) return null;
                requireNfc();
                if (current.path == WatchNfcSession.Path.RAW_UID_ONLY) {
                    evidence.append("\nExternal Reader Verification: UNVERIFIED (card stopped)\n");
                }
                session.restore();
                return getString(R.string.restored);
            }
            if (current != null && current.active && current.cardId.equals(card.id)) return null;
            if (!UidCodec.isSupportedLength(card.uid.length)) throw new IllegalArgumentException(getString(R.string.uid_error));
            requireNfc();
            WatchNfcSession.Path path = activationPath();
            if (path == null) {
                throw new WatchUiError.Condition(WatchUiError.OEM_UNAVAILABLE,
                        getString(WatchNfcRuntime.uidOnlySelected(this)
                                ? R.string.uid_only_unavailable : R.string.emulation_unavailable));
            }
            boolean rawConsent = hasRawConsent();
            if (path.usesRaw() && !rawConsent) {
                consentRequired[0] = true;
                return null;
            }
            if (current != null) session.restore();
            session.activate(card.id, card.uid, path, rawConsent);
            return getString(R.string.active);
        }, () -> { if (consentRequired[0]) confirmExperimentalRaw(() -> toggleCard(card)); }, requested);
    }

    private WatchNfcSession.Path activationPath() {
        return WatchNfcRuntime.path(this);
    }

    private boolean hasRawConsent() {
        return WatchNfcRuntime.hasRawConsent(this);
    }

    private void confirmExperimentalRaw(Runnable onConsent) {
        if (rawConsentDialog != null || !resumed || isFinishing() || isDestroyed()) return;
        Dialog dialog = watchDialog(R.string.experimental_nfc, body -> {
            addText(body, getString(R.string.experimental_nfc_note), 14, Color.WHITE);
            button(body, getString(R.string.try_experimental), () -> {
                rawConsentDialog.dismiss();
                runTask(() -> {
                    if (!WatchActivationPolicy.hasConsent(Build.FINGERPRINT, Build.FINGERPRINT)
                            || !getSharedPreferences("watch_experiments", MODE_PRIVATE).edit()
                            .putString("rawFirmware", Build.FINGERPRINT).commit()) {
                        throw new IllegalStateException("Could not save experimental NFC consent");
                    }
                    return null;
                }, onConsent);
            });
            button(body, getString(R.string.cancel), () -> rawConsentDialog.dismiss());
        });
        rawConsentDialog = dialog;
        dialog.setOnDismissListener(ignored -> { if (rawConsentDialog == dialog) rawConsentDialog = null; });
    }

    private void stopIfActive(String id) throws Exception {
        WatchNfcSession.Pending current = store.load();
        if (current != null && current.cardId.equals(id)) {
            requireNfc();
            session.restore();
        }
    }

    private void stopEmulation() {
        runTask(() -> { requireNfc(); session.restore(); return getString(R.string.restored); },
                null, Operation.RESTORE);
    }

    private void selectUidOnlyProfile(boolean uidOnly) {
        runTask(() -> {
            if (store.load() != null) {
                requireNfc();
                session.restore();
            }
            WatchNfcRuntime.setUidOnlySelected(this, uidOnly);
            WatchCardTileService.refresh(this);
            return null;
        }, null);
    }

    private String scheduleId;
    private final SharedPreferences.OnSharedPreferenceChangeListener scheduleChanged = (prefs, key) -> {
        if (resumed && !busy && screen == Screen.SCHEDULE) render();
    };

    private void renderSchedule() {
        addText("定時切換", 18, Color.WHITE);
        String last = WatchSwitchAlarm.prefs(this).getString("last", "");
        if (!last.isEmpty()) addText("上次執行 " + last, 13, ACCENT);
        if (!WatchNfcRuntime.uidOnlySelected(this) || !hasRawConsent()) {
            addText("請選擇手錶調校版，並先手動啟用一次卡片完成授權。", 13, Color.YELLOW);
        }
        if (!WatchSwitchAlarm.exact(this)) {
            addText("尚未允許精準鬧鐘，切換可能延遲。", 13, Color.YELLOW);
            button("設定精準鬧鐘", () -> {
                try {
                    startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                            android.net.Uri.parse("package:" + getPackageName())));
                } catch (RuntimeException unavailable) {
                    android.widget.Toast.makeText(this, "請到系統設定允許鬧鐘與提醒", android.widget.Toast.LENGTH_LONG).show();
                }
            });
        }
        for (SavedCard card : CardStore.getCards(this)) {
            button(card.name + "\n" + WatchSwitchAlarm.label(this, card.id), () -> {
                scheduleId = card.id;
                navigate(Screen.CLOCK);
            });
        }
        if (CardStore.getCards(this).isEmpty()) addText(getString(R.string.empty), 14, Color.WHITE);
        addText("依手錶當地時間切換。每張卡可設一個時間。可選擇每週指定星期或每天執行；單次結束後保留設定時間，不會再次執行。手錶鎖定或延遲達 15 分鐘時會略過。", 13, Color.LTGRAY);
        button("返回", this::navigateBack);
    }

    private android.widget.NumberPicker clockWheel(LinearLayout row, int max, int value, String label) {
        android.widget.NumberPicker picker = new android.widget.NumberPicker(this);
        picker.setMinValue(0);
        picker.setMaxValue(max);
        picker.setFormatter(n -> String.format(java.util.Locale.ROOT, "%02d", n));
        picker.setValue(value);
        picker.setContentDescription(label);
        picker.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        row.addView(picker, new LinearLayout.LayoutParams(0, dp(108), 1));
        return picker;
    }

    private void renderClock() {
        SavedCard card = findCard(scheduleId);
        if (card == null) {
            addText(getString(R.string.card_missing), 14, Color.WHITE);
            button("返回", this::navigateBack);
            return;
        }
        addText(card.name, 16, ACCENT);
        addText("小時　　分鐘", 13, Color.WHITE);
        java.time.LocalDateTime saved = WatchSwitchAlarm.configuredTime(this, card.id);
        addText("目前：" + WatchSwitchAlarm.label(this, card.id), 13, Color.LTGRAY);
        java.time.LocalTime initial = saved == null ? java.time.LocalTime.now().plusMinutes(5) : saved.toLocalTime();
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        content.addView(row, new LinearLayout.LayoutParams(-1, -2));
        android.widget.NumberPicker hour = clockWheel(row, 23, initial.getHour(), "小時");
        android.widget.NumberPicker minute = clockWheel(row, 59, initial.getMinute(), "分鐘");
        addText("重複執行（可多選）", 13, Color.WHITE);
        int days = WatchSwitchAlarm.repeatDays(this, card.id);
        android.widget.ToggleButton[] dayButtons = new android.widget.ToggleButton[7];
        String[] labels = {"一", "二", "三", "四", "五", "六", "日"};
        for (int start = 0; start < 7; start += 3) {
            LinearLayout daysRow = new LinearLayout(this);
            daysRow.setGravity(Gravity.CENTER);
            content.addView(daysRow, new LinearLayout.LayoutParams(-1, -2));
            for (int i = start; i < Math.min(start + 3, 7); i++) {
                android.widget.ToggleButton day = new android.widget.ToggleButton(this);
                day.setTextOn(labels[i]);
                day.setTextOff(labels[i]);
                day.setContentDescription("星期" + labels[i]);
                day.setChecked(((days == 0 ? WatchSwitchTime.ALL_DAYS : days) & (1 << i)) != 0);
                day.setText(labels[i]);
                day.setEnabled(!busy);
                day.setTextColor(Color.WHITE);
                day.setTextSize(14);
                day.setPadding(0, 0, 0, 0);
                day.setMinWidth(0);
                day.setMinimumWidth(0);
                day.setBackground(weekdayBackground(day.isChecked()));
                day.setOnCheckedChangeListener((button, checked) ->
                        button.setBackground(weekdayBackground(checked)));
                LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(46), dp(46));
                size.setMargins(dp(2), dp(2), dp(2), dp(2));
                daysRow.addView(day, size);
                dayButtons[i] = day;
            }
        }
        button("週一至週五", () -> selectDays(dayButtons, WatchSwitchTime.WEEKDAYS));
        button("週六、日", () -> selectDays(dayButtons, WatchSwitchTime.WEEKEND));
        button("全選（每天）", () -> selectDays(dayButtons, WatchSwitchTime.ALL_DAYS));
        button("儲存重複排程", () -> {
            int selected = 0;
            for (int i = 0; i < dayButtons.length; i++) if (dayButtons[i].isChecked()) selected |= 1 << i;
            if (selected == 0) {
                android.widget.Toast.makeText(this, "請至少選擇一個星期", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            saveTime(card.id, hour.getValue(), minute.getValue(), selected);
        });
        button("下次執行一次", () -> saveTime(card.id, hour.getValue(), minute.getValue(), 0));
        if (saved != null) button(WatchSwitchAlarm.time(this, card.id) == null ? "清除單次排程紀錄" : "取消這張卡的排程", () -> runTask(() -> {
            WatchSwitchAlarm.remove(this, card.id);
            return "已取消排程";
        }, () -> screen = Screen.SCHEDULE));
        button("返回", this::navigateBack);
    }

    private RippleDrawable weekdayBackground(boolean checked) {
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        shape.setColor(checked ? 0xFF177C45 : 0xFF303846);
        return ripple(shape);
    }

    private static void selectDays(android.widget.ToggleButton[] buttons, int days) {
        for (int i = 0; i < buttons.length; i++) buttons[i].setChecked((days & (1 << i)) != 0);
    }

    private void saveTime(String id, int hour, int minute, int days) {
        runTask(() -> {
            requireCard(id);
            WatchSwitchAlarm.save(this, id, java.time.LocalTime.of(hour, minute), days);
            return "已儲存排程";
        }, () -> screen = Screen.SCHEDULE);
    }

    private void renderSettings() {
        addText(getString(R.string.settings), 18, Color.WHITE);
        boolean uidOnly = WatchNfcRuntime.uidOnlySelected(this);
        int currentLabel = uidOnly ? R.string.profile_uid_only : R.string.profile_legacy;
        int alternative = uidOnly ? R.string.profile_legacy : R.string.profile_uid_only;
        addText(getString(R.string.mode_current, getString(currentLabel)), 16, ACCENT);
        button("定時切換", () -> navigate(Screen.SCHEDULE));
        if (pending != null && pending.path == WatchNfcSession.Path.RAW_UID_ONLY) {
            if (!recovery) addText(getString(R.string.uid_only_controller_verified, pending.testUid), 14, ACCENT);
            button(getString(R.string.restore), this::stopEmulation);
        }
        addText(getString(R.string.mode_watch_help), 13, Color.WHITE);
        addText(getString(R.string.mode_original_help), 13, Color.LTGRAY);
        if (pending == null || pending.path != WatchNfcSession.Path.RAW_UID_ONLY) {
            button(getString(R.string.mode_switch, getString(alternative)), () -> selectUidOnlyProfile(!uidOnly));
        }
        if (uidOnly) addText(getString(R.string.compact_controls), 13, Color.LTGRAY);
        button(getString(R.string.setup), () -> navigate(Screen.SETUP));
        button(getString(R.string.diagnostics), this::openDiagnostics);
        if (hasRawConsent()) button(getString(R.string.disable_experimental), () -> runTask(() -> {
            WatchNfcSession.Pending current = store.load();
            if (current != null && current.path.usesRaw()) {
                requireNfc();
                session.restore();
            }
            if (!getSharedPreferences("watch_experiments", MODE_PRIVATE).edit()
                    .remove("rawFirmware").commit()) throw new IllegalStateException("Could not save preference");
            return getString(R.string.experimental_disabled);
        }, null));
        if (!uidOnly) addText(getString(R.string.controls), 13, Color.LTGRAY);
        addText(getString(R.string.support_scope), 12, Color.LTGRAY);
        addText(BuildConfig.VERSION_NAME, 11, Color.GRAY);
        button(getString(R.string.back), this::navigateBack);
    }

    private void renderSetup() {
        addText(getString(R.string.setup), 18, Color.WHITE);
        if (hasPermission()) {
            addText(getString(R.string.permission_ready), 14, ACCENT);
        } else {
            addText(getString(R.string.reveal_developer_options), 13, Color.LTGRAY);
            button(getString(R.string.open_watch_settings),
                    () -> openSetupSettings(Settings.ACTION_DEVICE_INFO_SETTINGS));
            addText(getString(R.string.enable_debugging), 13, Color.LTGRAY);
            Intent debugging = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
            if (debugging.resolveActivity(getPackageManager()) != null) {
                button(getString(R.string.open_debugging),
                        () -> openSetupSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            }
            addText(getString(R.string.setup_note), 13, Color.LTGRAY);
            TextView command = addText(getString(R.string.grant_command, BuildConfig.APPLICATION_ID), 11, Color.WHITE);
            command.setTypeface(Typeface.MONOSPACE);
            command.setTextIsSelectable(true);
        }
        button(getString(R.string.back), this::navigateBack);
    }

    private void showSetupPrompt() {
        if (setupDialog != null || isFinishing() || isDestroyed()) return;
        permissionPromptShown = true;
        reopenSetupPrompt = false;
        Dialog dialog = watchDialog(R.string.setup_once, body -> {
            addText(body, getString(R.string.setup_short), 14, Color.WHITE);
            LinearLayout actions = new LinearLayout(this);
            body.addView(actions, new LinearLayout.LayoutParams(-1, -2));
            Button later = button(actions, getString(R.string.later), this::dismissSetupPrompt);
            Button setup = button(actions, getString(R.string.setup), () -> {
                dismissSetupPrompt(); navigate(Screen.SETUP);
            });
            for (Button action : new Button[]{later, setup}) {
                action.setMinWidth(0);
                action.setMinimumWidth(0);
                LinearLayout.LayoutParams layout = (LinearLayout.LayoutParams) action.getLayoutParams();
                layout.width = 0;
                layout.weight = 1;
                layout.leftMargin = dp(2);
                layout.rightMargin = dp(2);
            }
        });
        setupDialog = dialog;
        dialog.setOnDismissListener(ignored -> { if (setupDialog == dialog) setupDialog = null; });
    }

    private void dismissSetupPrompt() {
        if (setupDialog != null) { setupDialog.dismiss(); setupDialog = null; }
        reopenSetupPrompt = false;
    }

    private void renderDiagnostics() {
        addText(getString(R.string.diagnostics), 18, Color.WHITE);
        button(getString(R.string.prepare_report), () -> prepareReport(null));
        button(getString(R.string.send_report), this::beginReportTransfer);
        button(getString(R.string.back), this::navigateBack);
        addText(hasPermission() ? "已取得 NFC 設定權限" : "需要 ADB 授權", 13, Color.WHITE);
        addText(recovery ? "需要還原 NFC" : pending == null ? "目前已停止" : "正在模擬", 13, ACCENT);
        if (reportText.isEmpty()) return;
        TextView report = addText(reportText, 11, Color.LTGRAY);
        report.setVisibility(View.GONE);
        button("顯示或收合原始技術紀錄", () ->
                report.setVisibility(report.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        report.setGravity(Gravity.START);
        report.setTypeface(Typeface.MONOSPACE);
        report.setTextIsSelectable(true);
    }

    private static OemOperationReport activeAndroidReport(WatchNfcSession.Pending current, SavedCard card) {
        OemOperationReport report = OemNfcController.getLastOperationReport();
        if (current == null || !current.active || current.path != WatchNfcSession.Path.OEM
                || !Build.FINGERPRINT.equals(current.firmware) || card == null || !card.id.equals(current.cardId)
                || report == null || !report.isCompletedAndroidCall()
                || report.operation != OemOperationReport.Operation.ACTIVATE || !card.hasSameUid(report.uid)) {
            return null;
        }
        return report;
    }

    private void prepareReport(Runnable success) {
        WatchNfcSession.Pending current = pending;
        runTask(() -> {
            // A report must remain shareable when NFC/permission is missing or the GET fails.
            // Keep this read-only result separate from the last activation/restoration outcome.
            diagnosticEvidence = "Prepared: " + Instant.now() + "\n";
            OemOperationReport active = current == null ? null : activeAndroidReport(current, findCard(current.cardId));
            try {
                requireNfc();
                LegacyNfcDiagnostics.ProbeResult probe = LegacyNfcDiagnostics.runReadOnlyProbe(this);
                if (active != null) {
                    diagnosticEvidence += "Current Android profile readback: "
                            + active.classifyAndroidReadback(probe.configuration) + "\n";
                }
                diagnosticEvidence += probe.detailedSummary;
            } catch (Exception failure) {
                if (active != null) diagnosticEvidence += "Current Android profile readback: UNAVAILABLE\n";
                diagnosticEvidence += "READ-ONLY PROBE UNAVAILABLE\n"
                        + android.util.Log.getStackTraceString(failure);
            }
            return null;
        }, success, Operation.PREPARE_REPORT);
    }

    private void requireNfc() {
        WatchNfcRuntime.requireNfc(this, adapter);
    }

    private void openDiagnostics() {
        dismissError();
        screen = Screen.DIAGNOSTICS;
        // Preserve the failed operation report; opening diagnostics never repeats an NFC call.
        if (reportText.isEmpty()) runTask(() -> null, null);
        else render();
    }

    private void showErrorDialog() {
        Dialog dialog = watchDialog(errorTitle(), body -> {
            int reason;
            switch (uiError) {
                case NFC_UNAVAILABLE: reason = R.string.error_no_nfc; break;
                case OEM_UNAVAILABLE: reason = R.string.error_no_oem; break;
                case RECOVERY: reason = R.string.error_recovery; break;
                default: reason = R.string.error_generic;
            }
            String detail = message;
            addText(body, reason == R.string.error_generic && detail.matches("錯誤：.*[一-龥].*")
                    ? detail : getString(reason), 14, Color.WHITE);
            if (!reportText.isEmpty()) button(body, getString(R.string.send_report), this::beginReportTransfer);
            if (uiError == WatchUiError.RECOVERY) button(body, getString(R.string.restore), () -> {
                dismissError(); stopEmulation();
            });
            button(body, getString(R.string.diagnostics), this::openDiagnostics);
            button(body, getString(R.string.back), this::dismissError);
        });
        errorDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (errorDialog == dialog) { errorDialog = null; uiError = null; message = ""; }
        });
        getWindow().getDecorView().performHapticFeedback(HapticFeedbackConstants.REJECT);
    }

    private Dialog watchDialog(int titleId, java.util.function.Consumer<LinearLayout> controls) {
        Dialog dialog = new Dialog(this, android.R.style.Theme_Material_NoActionBar);
        dialog.setTitle(getString(titleId));
        ScrollView errorScroll = new ScrollView(this);
        errorScroll.setFillViewport(true);
        boolean round = getResources().getConfiguration().isScreenRound();
        errorScroll.setPadding(dp(round ? 28 : 16), dp(round ? 28 : 16),
                dp(round ? 28 : 16), dp(round ? 32 : 20));
        errorScroll.setClipToPadding(false);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER);
        errorScroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        TextView title = addText(body, getString(titleId), 18,
                titleId == R.string.setup_once || titleId == R.string.experimental_nfc ? ACCENT : ERROR);
        title.setAccessibilityHeading(true);
        title.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
        controls.accept(body);
        errorScroll.setOnGenericMotionListener((view, event) -> {
            if (event.getAction() != MotionEvent.ACTION_SCROLL) return false;
            float delta = event.getAxisValue(MotionEvent.AXIS_SCROLL);
            if (delta == 0) delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (delta == 0) return false;
            errorScroll.scrollBy(0, Math.round(-delta * dp(36)));
            return true;
        });
        dialog.setContentView(errorScroll);
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.BLACK));
            dialog.getWindow().setLayout(-1, -1);
            WindowInsetsController insets = dialog.getWindow().getInsetsController();
            if (insets != null) insets.hide(WindowInsets.Type.systemBars());
        }
        errorScroll.requestFocus();
        return dialog;
    }

    private int errorTitle() {
        if (uiError == WatchUiError.RECOVERY || errorOperation == Operation.RESTORE) return R.string.error_restore;
        if (errorOperation == Operation.START) return R.string.error_start;
        if (errorOperation == Operation.STOP) return R.string.error_stop;
        return R.string.error_action;
    }

    private void dismissError() {
        uiError = null;
        message = "";
        if (errorDialog != null) errorDialog.dismiss();
    }

    private boolean openSettings(String... actions) {
        for (String action : actions) {
            try {
                startActivity(new Intent(action));
                return true;
            } catch (ActivityNotFoundException | SecurityException ignored) {
                // Wear builds may expose only the main Settings screen.
            }
        }
        return false;
    }

    private void openSetupSettings(String section) {
        if (!openSettings(section, Settings.ACTION_SETTINGS)) {
            Toast.makeText(this, R.string.open_settings_manually, Toast.LENGTH_LONG).show();
        }
    }

    private void openNfcSettings() {
        boolean opened = openSettings(Settings.ACTION_NFC_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS,
                Settings.ACTION_SETTINGS);
        dismissError();
        if (!opened) navigate(Screen.SETUP);
    }

    private boolean hasPermission() {
        return checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }

    private SavedCard findCard(String id) {
        if (id == null) return null;
        for (SavedCard card : CardStore.getCards(this)) if (card.id.equals(id)) return card;
        return null;
    }

    private SavedCard requireCard(String id) {
        SavedCard card = findCard(id);
        if (card == null) throw new IllegalStateException(getString(R.string.card_missing));
        return card;
    }

    private void navigate(Screen target) {
        if (busy) return;
        if (target == Screen.SETUP && screen != Screen.SETUP) setupParent = screen;
        if (screen == Screen.RECEIVE && target != Screen.RECEIVE) cancelReceive();
        if (screen == Screen.SEND_REPORT && target != Screen.SEND_REPORT) cancelReport();
        screen = target;
        message = "";
        render();
    }

    private void navigateBack() {
        if (busy) return;
        hideKeyboard();
        if (screen == Screen.CARDS) finish();
        else if (screen == Screen.CLOCK) navigate(Screen.SCHEDULE);
        else if (screen == Screen.SCHEDULE) navigate(Screen.SETTINGS);
        else if (screen == Screen.SETUP) navigate(setupParent);
        else navigate(screen == Screen.DIAGNOSTICS ? Screen.SETTINGS : Screen.CARDS);
    }

    private void renderReceive() {
        addText(getString(R.string.receive_cards), 18, Color.WHITE);
        addText(receiveMessage.isEmpty() ? getString(R.string.receive_stopped) : receiveMessage,
                14, Color.LTGRAY);
        addText(getString(R.string.receive_note), 12, Color.LTGRAY);
        if (receiveLink == null) button(getString(R.string.receive_retry), this::beginReceive);
        button(getString(R.string.cancel), () -> navigate(Screen.CARDS));
    }

    private void beginReceive() {
        if (busy || receiveLink != null) return;
        screen = Screen.RECEIVE;
        message = "";
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            receiveMessage = getString(R.string.receive_permission);
            render();
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, RECEIVE_PERMISSION);
            return;
        }
        startReceive();
    }

    @android.annotation.SuppressLint("MissingPermission")
    private void startReceive() {
        try {
            android.bluetooth.BluetoothManager manager = getSystemService(android.bluetooth.BluetoothManager.class);
            android.bluetooth.BluetoothAdapter bluetooth = manager == null ? null : manager.getAdapter();
            if (bluetooth == null || !bluetooth.isEnabled()) {
                receiveMessage = getString(R.string.receive_bluetooth);
                render();
                return;
            }
            receiveMessage = getString(R.string.receive_wait);
            receiveLink = LocalWatchLink.receive(bluetooth, getApplicationContext(), new LocalWatchLink.Callback() {
                @Override public void complete(WatchCardPacket.Result result) {
                    WatchCardTileService.refresh(WatchActivity.this);
                    cancelReceive();
                    if (isDestroyed() || isFinishing()) return;
                    screen = Screen.CARDS;
                    message = getString(R.string.receive_done, result.added, result.skipped);
                    render();
                }
                @Override public void failed(boolean timeout) {
                    cancelReceive();
                    if (isDestroyed() || isFinishing()) return;
                    receiveMessage = getString(timeout ? R.string.receive_timeout : R.string.receive_failed);
                    render();
                }
            });
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            render();
        } catch (SecurityException failure) {
            receiveMessage = getString(R.string.receive_permission);
            render();
        }
    }

    private void cancelReceive() {
        if (receiveLink != null) {
            receiveLink.close();
            receiveLink = null;
            receiveMessage = getString(R.string.receive_stopped);
            if (!busy) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void renderReportTransfer() {
        addText(getString(R.string.send_report), 18, Color.WHITE);
        addText(transferMessage.isEmpty() ? getString(R.string.report_stopped) : transferMessage,
                14, Color.LTGRAY);
        addText(getString(R.string.report_privacy), 12, Color.LTGRAY);
        if (reportLink == null) button(getString(R.string.receive_retry), this::beginReportTransfer);
        button(getString(R.string.back), () -> navigate(Screen.DIAGNOSTICS));
    }

    private void beginReportTransfer() {
        if (busy || reportLink != null) return;
        dismissError();
        if (!reportPrepared) {
            prepareReport(this::offerPreparedReport);
            return;
        }
        offerPreparedReport();
    }

    private void offerPreparedReport() {
        // Preparation can finish after Home/ambient mode; never open a transfer in background.
        if (!resumed || isFinishing()) return;
        screen = Screen.SEND_REPORT;
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            transferMessage = getString(R.string.report_permission);
            render();
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REPORT_PERMISSION);
        } else startReportTransfer();
    }

    @android.annotation.SuppressLint("MissingPermission")
    private void startReportTransfer() {
        try {
            android.bluetooth.BluetoothManager manager = getSystemService(android.bluetooth.BluetoothManager.class);
            android.bluetooth.BluetoothAdapter bluetooth = manager == null ? null : manager.getAdapter();
            if (bluetooth == null || !bluetooth.isEnabled()) {
                transferMessage = getString(R.string.receive_bluetooth);
                render(); return;
            }
            byte[] report = WatchReportPacket.encode(reportText);
            transferMessage = getString(R.string.report_wait);
            reportLink = WatchReportLink.offer(bluetooth, report, new WatchReportLink.Callback() {
                @Override public void complete(String ignored) {
                    cancelReport();
                    if (isDestroyed() || isFinishing()) return;
                    transferMessage = getString(R.string.report_done);
                    getWindow().getDecorView().performHapticFeedback(HapticFeedbackConstants.CONFIRM);
                    render();
                }
                @Override public void failed(boolean timeout) {
                    cancelReport();
                    if (isDestroyed() || isFinishing()) return;
                    transferMessage = getString(timeout ? R.string.report_timeout : R.string.report_failed);
                    render();
                }
            });
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } catch (SecurityException failure) {
            transferMessage = getString(R.string.report_permission);
        } catch (java.io.IOException failure) {
            transferMessage = getString(R.string.report_limit);
        }
        render();
    }

    private void cancelReport() {
        if (reportLink == null) return;
        reportLink.close();
        reportLink = null;
        transferMessage = getString(R.string.report_stopped);
        if (!busy) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == RECEIVE_PERMISSION && screen == Screen.RECEIVE) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startReceive();
            else { receiveMessage = getString(R.string.receive_permission); render(); }
        }
        if (requestCode == REPORT_PERMISSION && screen == Screen.SEND_REPORT) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startReportTransfer();
            else { transferMessage = getString(R.string.report_permission); render(); }
        }
    }

    private interface Job { String run() throws Exception; }

    private void runTask(Job job, Runnable success) {
        runTask(job, success, Operation.OTHER);
    }

    private void runTask(Job job, Runnable success, Operation requested) {
        if (busy) return;
        reportPrepared = false;
        if (requested != Operation.PREPARE_REPORT) diagnosticEvidence = "";
        String targetCardId = busyCardId;
        boolean hadRecovery = recovery;
        CardRow toggle = screen == Screen.CARDS
                && (requested == Operation.START || requested == Operation.STOP) ? cardRows.get(targetCardId) : null;
        inlineError = null;
        inlineCardId = null;
        busy = true;
        message = "";
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Runnable showProgress = () -> {
            if (toggle != null && toggle.face.isShown()) toggle.showProgress(requested);
        };
        if (toggle == null) {
            render();
        } else {
            if (inlineStatus != null) {
                content.removeView(inlineStatus);
                inlineStatus = null;
            }
            if (resultStatus != null) {
                content.removeView(resultStatus);
                resultStatus = null;
            }
            setCardActionsEnabled(false);
            handler.postDelayed(showProgress, CARD_PROGRESS_DELAY_MS);
        }
        WatchNfcRuntime.WORK.execute(() -> {
            long previousRevision = store.revision();
            String result = null;
            boolean completed = false;
            Throwable operationFailure = null;
            try { result = job.run(); completed = true; }
            catch (Throwable failure) {
                operationFailure = failure;
                evidence.append("\nOPERATION FAILURE\n").append(android.util.Log.getStackTraceString(failure));
                result = getString(R.string.error, describe(failure));
                if (failure.getSuppressed().length > 0) result += "\n" + getString(R.string.recovery);
            }
            if (store.revision() != previousRevision) {
                if (completed) WatchNfcRuntime.tilePreferences(this).edit().remove("error").apply();
                WatchCardTileService.refresh(this);
            }
            String report;
            try {
                report = buildReport(result == null ? lastResult : result);
                Files.write(new File(getFilesDir(), "nfc-diagnostics.txt").toPath(), report.getBytes(StandardCharsets.UTF_8));
            } catch (Throwable failure) {
                report = "REPORT FAILURE\n" + android.util.Log.getStackTraceString(failure) + "\n" + evidence;
            }
            String finalResult = result;
            String finalReport = report;
            boolean succeeded = completed;
            Throwable finalFailure = operationFailure;
            runOnUiThread(() -> {
                handler.removeCallbacks(showProgress);
                if (isDestroyed()) return;
                if (toggle != null && cardRows.get(targetCardId) == toggle) {
                    toggle.hideProgress();
                    setCardActionsEnabled(true);
                }
                busy = false;
                busyCardId = null;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (finalResult != null) {
                    lastResult = finalResult;
                    message = succeeded && requested != Operation.OTHER ? "" : finalResult;
                }
                reportText = finalReport;
                reportPrepared = succeeded && requested == Operation.PREPARE_REPORT;
                if (!succeeded) {
                    boolean needsRecovery = finalFailure.getSuppressed().length > 0;
                    try {
                        WatchNfcSession.Pending current = store.load();
                        needsRecovery |= current != null && (!current.active
                                || !Build.FINGERPRINT.equals(current.firmware)
                                || requested == Operation.STOP || requested == Operation.RESTORE);
                    } catch (Exception ignored) { needsRecovery = true; }
                    showFailure(finalFailure, needsRecovery, requested, targetCardId);
                }
                if (succeeded && success != null) success.run();
                if (succeeded && screen == Screen.CARDS && finalResult != null) {
                    getWindow().getDecorView().performHapticFeedback(HapticFeedbackConstants.CONFIRM);
                }
                render(succeeded && toggle != null && cardRows.get(targetCardId) == toggle && !hadRecovery && !busy);
                if (!permissionPromptShown && !hasPermission() && screen == Screen.CARDS
                        && uiError == null) showSetupPrompt();
            });
        });
    }

    private void showFailure(Throwable failure, boolean needsRecovery, Operation requested, String cardId) {
        WatchUiError kind = WatchUiError.from(failure, needsRecovery, hasPermission());
        if (kind == WatchUiError.PERMISSION || kind == WatchUiError.NFC_OFF) {
            inlineError = kind;
            inlineCardId = cardId;
            uiError = null;
            message = "";
        } else {
            uiError = kind;
            errorOperation = requested;
        }
    }

    private String buildReport(String result) {
        StringBuilder output = new StringBuilder("EMULA WEAR\n").append(Instant.now()).append('\n')
                .append(BuildConfig.APPLICATION_ID).append(' ').append(BuildConfig.VERSION_NAME)
                .append("\nManufacturer: ").append(Build.MANUFACTURER)
                .append("\nModel: ").append(Build.MODEL)
                .append("\nDevice: ").append(Build.DEVICE)
                .append("\nAndroid: ").append(Build.VERSION.RELEASE).append(" / API ").append(Build.VERSION.SDK_INT)
                .append("\nFingerprint: ").append(Build.FINGERPRINT)
                .append("\nSecurity patch: ").append(Build.VERSION.SECURITY_PATCH)
                .append("\nActivation scope: Android 15+ watches; no model restriction")
                .append("\nWRITE_SECURE_SETTINGS: ").append(hasPermission())
                .append("\nNFC adapter: ").append(adapter != null).append('\n').append(adapterEvidence)
                .append("\nNFC enabled: ").append(adapter != null && adapter.isEnabled())
                .append("\nExperimental raw consent for current firmware: ").append(hasRawConsent())
                .append("\nSelected Profile: ").append(getString(WatchNfcRuntime.uidOnlySelected(this)
                        ? R.string.profile_uid_only : R.string.profile_legacy))
                .append("\nRaw NCI API: ").append(LegacyNfcDiagnostics.isRawNciApiAvailable(this))
                .append("\nPolling method (foreground): ").append(LegacyNfcController.pollingMethod(this))
                .append("\nAvailable activation path: ").append(activationPath())
                .append("\n\n").append(OemNfcController.inspectCapabilities(this).format(true));
        for (String feature : new String[] {"android.hardware.type.watch", "android.hardware.nfc",
                "android.hardware.nfc.hce", "android.hardware.nfc.hcef", "android.hardware.nfc.ese"}) {
            output.append('\n').append(feature).append(": ").append(getPackageManager().hasSystemFeature(feature));
        }
        try {
            WatchNfcSession.Pending current = store.load();
            output.append("\nPending restore: ").append(current != null);
            if (current != null) output.append("\nPath: ").append(current.path)
                    .append("\nConfigured: ").append(current.active)
                    .append("\nSaved firmware: ").append(current.firmware)
                    .append("\nOriginal snapshot: ").append(current.snapshot);
            if (current != null && current.active) output.append("\nExternal reader observation: not recorded");
        } catch (Exception failure) { output.append("\nPending state failure: ").append(failure); }
        String tileOperation = WatchNfcRuntime.tilePreferences(this).getString("lastOperation", "");
        if (!tileOperation.isEmpty()) output.append("\n\nLAST TILE OPERATION\n").append(tileOperation);
        return output.append("\n\nRESULT\n").append(result)
                .append("\n\nOPERATIONS\n").append(evidence)
                .append("\n\nREPORT DIAGNOSTIC\n").append(diagnosticEvidence.isEmpty()
                        ? "Not prepared yet" : diagnosticEvidence)
                .append("\n\nADB permission:\n")
                .append(getString(R.string.grant_command, BuildConfig.APPLICATION_ID)).toString();
    }

    private EditText input(String hint, String value, boolean hex) {
        EditText field = new EditText(this);
        field.setId(hex ? R.id.card_uid_input : R.id.card_name_input);
        field.setHint(hint);
        field.setTextColor(Color.WHITE);
        field.setHintTextColor(Color.LTGRAY);
        field.setTextSize(16);
        field.setSingleLine(true);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | (hex ? InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS : InputType.TYPE_TEXT_FLAG_CAP_SENTENCES));
        InputFilter hexOnly = (source, start, end, destination, replaceStart, replaceEnd) -> {
            for (int index = start; index < end; index++) {
                char valueAt = source.charAt(index);
                if (!(valueAt >= '0' && valueAt <= '9') && !(valueAt >= 'A' && valueAt <= 'F')) return "";
            }
            return null;
        };
        field.setFilters(hex ? new InputFilter[] {new InputFilter.AllCaps(), hexOnly, new InputFilter.LengthFilter(20)}
                : new InputFilter[] {new InputFilter.LengthFilter(40)});
        field.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                | (hex ? EditorInfo.IME_FLAG_FORCE_ASCII : 0));
        if (hex) field.setTypeface(Typeface.MONOSPACE);
        field.setText(value);
        field.setEnabled(!busy);
        content.addView(field, new LinearLayout.LayoutParams(-1, dp(52)));
        return field;
    }

    private interface OnText { void changed(String value); }
    private static TextWatcher watcher(OnText change) {
        return new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { change.changed(s.toString()); }
            @Override public void afterTextChanged(Editable text) {}
        };
    }

    private TextView addText(String value, int size, int color) {
        return addText(content, value, size, color);
    }

    private TextView addText(LinearLayout parent, String value, int size, int color) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setGravity(Gravity.CENTER);
        text.setPadding(0, dp(6), 0, dp(6));
        parent.addView(text, new LinearLayout.LayoutParams(-1, -2));
        return text;
    }

    private Button button(String label, Runnable action) {
        return button(content, label, action);
    }

    private Button button(LinearLayout parent, String label, Runnable action) {
        Button button = makeButton(label, action);
        parent.addView(button, buttonLayout());
        return button;
    }

    private LinearLayout.LayoutParams buttonLayout() {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = dp(4);
        layout.bottomMargin = dp(4);
        return layout;
    }

    private Button makeButton(String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextColor(Color.WHITE);
        button.setTextSize(15);
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(10), dp(8), dp(10), dp(8));
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(0xFF1E2939);
        shape.setCornerRadius(dp(28));
        button.setBackground(ripple(shape));
        button.setEnabled(!busy);
        button.setAlpha(busy ? 0.45f : 1f);
        button.setOnClickListener(view -> { if (!busy) action.run(); });
        return button;
    }

    private static RippleDrawable ripple(GradientDrawable shape) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape, null);
    }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        if (focus != null) ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(focus.getWindowToken(), 0);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private static String describe(Throwable failure) {
        return WatchNfcRuntime.userError(failure);
    }
}
