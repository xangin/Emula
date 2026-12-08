package dev.dunno.emula;

import android.content.Context;

import androidx.wear.protolayout.ActionBuilders;
import androidx.wear.protolayout.ColorBuilders.LinearGradient;
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters;
import androidx.wear.protolayout.DimensionBuilders.BoundingBoxRatio;
import androidx.wear.protolayout.LayoutElementBuilders.*;
import androidx.wear.protolayout.ModifiersBuilders.*;
import androidx.wear.protolayout.ResourceBuilders.*;
import androidx.wear.protolayout.TimelineBuilders.Timeline;
import androidx.wear.protolayout.TypeBuilders.FloatProp;
import androidx.wear.protolayout.expression.VersionBuilders.VersionInfo;
import androidx.wear.tiles.TileBuilders.Tile;


import java.util.List;

import static androidx.wear.protolayout.ColorBuilders.argb;
import static androidx.wear.protolayout.DimensionBuilders.dp;
import static androidx.wear.protolayout.DimensionBuilders.expand;
import static androidx.wear.protolayout.DimensionBuilders.sp;
import static androidx.wear.protolayout.LayoutElementBuilders.*;
import static androidx.wear.protolayout.ModifiersBuilders.SEMANTICS_ROLE_BUTTON;
import static dev.dunno.emula.WatchTileAction.Kind;

final class WatchTileLayout {
    static final String VERSION = "4";
    private static final int SURFACE = 0xff30343c, WHITE = 0xfff4f6fa;
    private final Context context;
    private final float width;
    private final VersionInfo schema;

    WatchTileLayout(Context context, DeviceParameters device) {
        this.context = context;
        int screenWidth = device.getScreenWidthDp();
        width = Math.min(188, (screenWidth > 0 ? screenWidth : 192) * .81f);
        schema = device.getRendererSchemaVersion();
    }

    static Resources resources() {
        return new Resources.Builder().setVersion(VERSION)
                .addIdToImageMapping("active", resource(R.drawable.ic_active_card)).build();
    }

    private static ImageResource resource(int drawable) {
        return new ImageResource.Builder().setAndroidResourceByResId(
                new AndroidImageResourceByResId.Builder().setResourceId(drawable).build()).build();
    }

    Tile working(boolean start) {
        return tile(text(context.getString(start ? R.string.starting : R.string.stopping), 18, WHITE, 1));
    }

    Tile cards(List<SavedCard> cards, WatchNfcSession.Pending pending, long revision, String error) {
        if (pending != null && (!pending.active || !android.os.Build.FINGERPRINT.equals(pending.firmware)
                || cards.stream().noneMatch(card -> card.id.equals(pending.cardId)))) {
            return tile(column().addContent(text(context.getString(R.string.recovery), 15, WHITE, 2))
                    .addContent(gap(8)).addContent(openApp()).build());
        }
        if (cards.isEmpty()) {
            return tile(column().addContent(text(context.getString(R.string.tile_no_cards), 17, WHITE, 2))
                    .addContent(gap(6)).addContent(openApp()).build());
        }
        Column.Builder rows = column();
        for (int i = 0; i < cards.size(); i++) {
            if (i > 0) rows.addContent(gap(8));
            SavedCard card = cards.get(i);
            rows.addContent(cardView(card, pending != null && pending.cardId.equals(card.id), revision));
        }
        if (!error.isEmpty()) rows.addContent(gap(4)).addContent(text(error, 12, WHITE, 2));
        return tile(rows.build());
    }

    // Round up the absolute fallback used by a renderer with a whole-second clock.
    static long displayStopMillis(long deadlineMillis) {
        return ((deadlineMillis + 999) / 1000) * 1000;
    }

    static long feedbackDelayMillis(long stopAt, long presentedUntil, long now) {
        return Math.max(0, Math.min(presentedUntil, stopAt + 1000L) - now);
    }

    private Box cardView(SavedCard card, boolean active, long revision) {
        String name = card.name;
        String verb = context.getString(active ? R.string.tile_stop : R.string.tile_start);
        float hue = card.hueOrDefault(0);
        int[] colors = CardPalette.gradientColors(hue, false);
        Background.Builder fill = background(colors[0], 28);
        if (supports(500)) fill.setBrush(new LinearGradient.Builder(argb(colors[0]), argb(colors[1]))
                .setEndY(new BoundingBoxRatio.Builder(new FloatProp.Builder(1f).build()).build()).build());
        Modifiers face = action(verb + " " + name,
                new WatchTileAction(active ? Kind.STOP : Kind.START, revision, card.id))
                .setBackground(fill.build()).build();
        Row.Builder label = new Row.Builder().setVerticalAlignment(VERTICAL_ALIGN_CENTER);
        if (active) label.addContent(icon("active", 29)).addContent(space(6));
        label.addContent(new Box.Builder().setWidth(dp(width - (active ? 65 : 30)))
                .setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER).addContent(text(name, 18, WHITE, 2)).build());
        Box.Builder cardFace = new Box.Builder().setWidth(dp(width)).setHeight(dp(58)).setModifiers(face)
                .setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER).setVerticalAlignment(VERTICAL_ALIGN_CENTER)
                .addContent(label.build());
        if (active) {
            // The renderer draws a gradient brush as a fill. Give the outline its own
            // foreground layer, as WatchCardSwipe does, so it survives that drawing path.
            Modifiers outline = new Modifiers.Builder().setBackground(background(0x00000000, 28).build())
                    .setBorder(new Border.Builder().setWidth(dp(2)).setColor(argb(CardPalette.ACTIVE_OUTLINE)).build())
                    .build();
            cardFace.addContent(new Box.Builder().setWidth(expand()).setHeight(expand()).setModifiers(outline).build());
        }
        return cardFace.build();
    }

    private Box openApp() {
        String label = context.getString(R.string.tile_open);
        ActionBuilders.AndroidActivity app = new ActionBuilders.AndroidActivity.Builder()
                .setPackageName(context.getPackageName()).setClassName(WatchActivity.class.getName()).build();
        Modifiers modifiers = action(label, "open", new ActionBuilders.LaunchAction.Builder().setAndroidActivity(app).build())
                .setBackground(background(SURFACE, 24).build()).build();
        return new Box.Builder().setWidth(dp(width * .8f)).setHeight(dp(48)).setModifiers(modifiers)
                .setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER).setVerticalAlignment(VERTICAL_ALIGN_CENTER)
                .addContent(text(label, 15, WHITE, 1)).build();
    }

    private static Modifiers.Builder action(String description, WatchTileAction tap) {
        return action(description, tap.id(), new ActionBuilders.LoadAction.Builder().build());
    }

    private static Modifiers.Builder action(String description, String id, ActionBuilders.Action action) {
        return new Modifiers.Builder().setClickable(new Clickable.Builder().setId(id).setOnClick(action).build())
                .setSemantics(new Semantics.Builder().setContentDescription(description).setRole(SEMANTICS_ROLE_BUTTON).build());
    }

    private boolean supports(int minor) { return schema.getMajor() > 1 || schema.getMinor() >= minor; }
    private Column.Builder column() { return new Column.Builder().setWidth(dp(width)).setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER); }
    private static Background.Builder background(int color, int radius) {
        return new Background.Builder().setColor(argb(color)).setCorner(new Corner.Builder().setRadius(dp(radius)).build());
    }
    private static Image icon(String id, int size) { return new Image.Builder().setResourceId(id).setWidth(dp(size)).setHeight(dp(size)).build(); }
    private static Spacer space(int width) { return new Spacer.Builder().setWidth(dp(width)).build(); }
    private static Spacer gap(int height) { return new Spacer.Builder().setHeight(dp(height)).build(); }
    private static Text text(String value, int size, int color, int lines) {
        return new Text.Builder().setText(value).setMaxLines(lines).setOverflow(TEXT_OVERFLOW_ELLIPSIZE)
                .setMultilineAlignment(TEXT_ALIGN_CENTER).setFontStyle(new FontStyle.Builder()
                        .setSize(sp(size)).setColor(argb(color)).build()).build();
    }
    private static Box.Builder centeredBox() {
        return new Box.Builder().setWidth(expand()).setHeight(expand())
                .setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER).setVerticalAlignment(VERTICAL_ALIGN_CENTER);
    }
    private static Box center(LayoutElement body) { return centeredBox().addContent(body).build(); }
    private static Tile tile(LayoutElement body) {
        return new Tile.Builder().setResourcesVersion(VERSION).setTileTimeline(Timeline.fromLayoutElement(center(body))).build();
    }
}
