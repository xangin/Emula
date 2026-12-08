package dev.dunno.emula;

import java.util.List;

/** The target of each displayed button is explicit, even if Wear delivers an old tap. */
final class WatchTileAction {
    enum Kind { START, STOP }
    final Kind kind;
    final long revision;
    final String target;

    WatchTileAction(Kind kind, long revision, String target) {
        this.kind = kind;
        this.revision = revision;
        this.target = target;
    }

    String id() {
        return kind.name() + ":" + revision + ":" + target;
    }

    static WatchTileAction parse(String id) {
        if (id == null || id.isEmpty()) return null;
        String[] fields = id.split(":", 3);
        if (fields.length != 3 || fields[2].isEmpty()) return null;
        try {
            return new WatchTileAction(Kind.valueOf(fields[0]), Long.parseLong(fields[1]), fields[2]);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    boolean applies(long currentRevision, String visibleTarget, WatchNfcSession.Pending pending) {
        if (currentRevision != revision) return false;
        if (kind == Kind.STOP) return pending != null && pending.cardId.equals(target);
        return target.equals(visibleTarget) && (pending == null
                || (pending.active && !pending.cardId.equals(target)));
    }

    // Keep both positions stable when switching. Always include an active card farther down the list.
    static List<SavedCard> visible(List<SavedCard> cards, WatchNfcSession.Pending pending) {
        if (cards.size() <= 2) return cards;
        if (pending != null && !cards.get(0).id.equals(pending.cardId)) {
            for (SavedCard card : cards) {
                if (card.id.equals(pending.cardId)) return List.of(cards.get(0), card);
            }
        }
        return cards.subList(0, 2);
    }
}
