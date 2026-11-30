package org.Cry_Legende.sHQueue.velocity;

import com.velocitypowered.api.proxy.Player;
import net.kyori.adventure.bossbar.BossBar;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Barre de boss de chaque joueur en file : sa place, l'état du serveur, le temps estimé. Un paquet ne part que si le
 * texte, la couleur ou le remplissage changent.
 * <p>
 * Utilisée par le seul fil de SHQueue.
 */
final class Display {

    private static final class Shown {
        final BossBar bar;
        String text;
        BossBar.Color color;
        float progress;

        Shown(BossBar bar, String text, BossBar.Color color, float progress) {
            this.bar = bar;
            this.text = text;
            this.color = color;
            this.progress = progress;
        }
    }

    private final Map<UUID, Shown> shown = new HashMap<>();
    private BossBar.Overlay overlay = BossBar.Overlay.PROGRESS;
    private boolean enabled = true;

    void configure(boolean enabled, BossBar.Overlay overlay) {
        this.enabled = enabled;
        if (this.overlay != overlay) {
            this.overlay = overlay;
            for (Shown s : shown.values()) {
                s.bar.overlay(overlay);
            }
        }
    }

    boolean enabled() {
        return enabled;
    }

    /** Montre ou met à jour la barre du joueur. */
    void update(Player player, String text, BossBar.Color color, float progress) {
        if (!enabled) {
            hide(player);
            return;
        }
        float clamped = Math.max(0f, Math.min(1f, progress));
        Shown s = shown.get(player.getUniqueId());
        if (s == null) {
            BossBar bar = BossBar.bossBar(Text.legacy(text), clamped, color, overlay);
            shown.put(player.getUniqueId(), new Shown(bar, text, color, clamped));
            player.showBossBar(bar);
            return;
        }
        if (!text.equals(s.text)) {
            s.text = text;
            s.bar.name(Text.legacy(text));
        }
        if (color != s.color) {
            s.color = color;
            s.bar.color(color);
        }
        if (Math.abs(clamped - s.progress) > 0.001f) {
            s.progress = clamped;
            s.bar.progress(clamped);
        }
    }

    /** Après un changement de serveur : la barre est renvoyée au client, qui a pu l'effacer. */
    void reattach(Player player) {
        Shown s = shown.get(player.getUniqueId());
        if (s != null) {
            player.hideBossBar(s.bar);
            player.showBossBar(s.bar);
        }
    }

    void hide(Player player) {
        Shown s = shown.remove(player.getUniqueId());
        if (s != null) {
            player.hideBossBar(s.bar);
        }
    }

    /** Le joueur a quitté le proxy : rien à lui envoyer. */
    void forget(UUID id) {
        shown.remove(id);
    }

    void hideAll(java.util.function.Function<UUID, Player> players) {
        for (Map.Entry<UUID, Shown> entry : shown.entrySet()) {
            Player player = players.apply(entry.getKey());
            if (player != null) {
                player.hideBossBar(entry.getValue().bar);
            }
        }
        shown.clear();
    }
}
