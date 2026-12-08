package dev.dunno.emula;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.nfc.NfcAdapter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;

import androidx.concurrent.futures.CallbackToFutureAdapter;
import androidx.wear.protolayout.ResourceBuilders;
import androidx.wear.tiles.RequestBuilders;
import androidx.wear.tiles.TileBuilders;
import androidx.wear.tiles.TileService;

import com.google.common.util.concurrent.ListenableFuture;

import java.util.List;

public final class WatchCardTileService extends TileService {
    private final Handler main = new Handler(Looper.getMainLooper());

    static void refresh(Context context) {
        TileService.getUpdater(context).requestUpdate(WatchCardTileService.class);
    }

    static void refresh(Context context, int tileId) {
        if (tileId > 0) TileService.getUpdater(context).requestUpdate(WatchCardTileService.class, tileId);
        else refresh(context);
    }

    @Override protected ListenableFuture<TileBuilders.Tile> onTileRequest(RequestBuilders.TileRequest request) {
        return CallbackToFutureAdapter.getFuture(result -> {
            WatchNfcRuntime.WORK.execute(() -> {
                try { handle(request, result); }
                catch (RuntimeException failure) { result.setException(failure); }
            });
            return "Emula card tile";
        });
    }

    @Override protected ListenableFuture<ResourceBuilders.Resources> onTileResourcesRequest(
            RequestBuilders.ResourcesRequest request) {
        return CallbackToFutureAdapter.getFuture(result -> {
            result.set(WatchTileLayout.resources());
            return "Emula tile resources";
        });
    }

    private void handle(RequestBuilders.TileRequest request,
            CallbackToFutureAdapter.Completer<TileBuilders.Tile> result) {
        int tileId = request.getTileId();
        SharedPreferences prefs = WatchNfcRuntime.tilePreferences(this);
        WatchSessionStore store = new WatchSessionStore(this);
        List<SavedCard> cards = CardStore.getCards(this);
        WatchNfcSession.Pending pending = store.load();
        WatchTileLayout layout = new WatchTileLayout(this, request.getDeviceConfiguration());
        WatchTileAction tap = WatchTileAction.parse(request.getCurrentState().getLastClickableId());
        List<SavedCard> visible = WatchTileAction.visible(cards, pending);
        SavedCard target = null;
        for (SavedCard card : visible) {
            if (tap != null && card.id.equals(tap.target)) target = card;
        }
        boolean operated = tap != null && tap.applies(store.revision(), target == null ? "" : target.id, pending)
                && store.consumeTap(tap.revision);
        if (operated) {
            Runnable progress = () -> result.set(layout.working(tap.kind == WatchTileAction.Kind.START));
            main.postDelayed(progress, 1200);
            try {
                operate(tap, target, store, pending);
                pending = store.load();
                visible = WatchTileAction.visible(cards, pending);
            } finally {
                main.removeCallbacks(progress);
            }
        }
        long revision = store.revision();
        boolean delivered = result.set(layout.cards(visible, pending, revision, prefs.getString("error", "")));
        if (delivered && pending == null) WatchStopAlarm.idleTileDelivered(tileId, revision);
        if (operated) refresh(this);
    }

    private void operate(WatchTileAction tap, SavedCard card, WatchSessionStore store,
            WatchNfcSession.Pending pending) {
        Context context = getApplicationContext();
        StringBuilder evidence = new StringBuilder();
        Exception problem = null;
        WatchNfcSession session = new WatchNfcSession(store, new WatchHardwareBackend(context, evidence),
                Build.FINGERPRINT);
        try {
            WatchNfcRuntime.requireNfc(context, NfcAdapter.getDefaultAdapter(context));
            if (tap.kind == WatchTileAction.Kind.STOP) {
                if (pending.path.usesRaw()
                        && "UNAVAILABLE".equals(LegacyNfcController.pollingMethod(context))) {
                    throw new IllegalStateException(getString(R.string.tile_foreground));
                }
                if (pending.path == WatchNfcSession.Path.RAW_UID_ONLY) {
                    evidence.append("External Reader Verification: UNVERIFIED (tile stopped)\n");
                }
                session.restore();
            } else {
                KeyguardManager keyguard = getSystemService(KeyguardManager.class);
                if (keyguard != null && keyguard.isDeviceLocked()) {
                    throw new IllegalStateException(getString(R.string.tile_unlock));
                }
                WatchNfcSession.Path path = WatchNfcRuntime.path(context);
                boolean consent = WatchNfcRuntime.hasRawConsent(context);
                if (path == null || (path.usesRaw() && !consent)) {
                    throw new IllegalStateException(getString(R.string.tile_foreground));
                }
                if (pending != null) {
                    if (pending.path.usesRaw() && "UNAVAILABLE".equals(LegacyNfcController.pollingMethod(context))) {
                        throw new IllegalStateException(getString(R.string.tile_foreground));
                    }
                    session.restore();
                }
                session.activate(card.id, card.uid, path, consent);
            }
        } catch (Exception failure) {
            problem = failure;
        }
        WatchNfcRuntime.recordTileResult(this, "TILE " + tap.kind, evidence, problem);
        if (problem == null) {
            int effect = tap.kind == WatchTileAction.Kind.START ? VibrationEffect.EFFECT_CLICK : VibrationEffect.EFFECT_TICK;
            TouchFeedback.play(context, VibrationEffect.createPredefined(effect));
        }
    }
}
