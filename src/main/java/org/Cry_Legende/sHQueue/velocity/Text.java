package org.Cry_Legende.sHQueue.velocity;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextReplacementConfig;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.util.Map;

/** Textes en codes & (et &#RRGGBB) vers composants. */
final class Text {

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder()
        .character('&')
        .hexCharacter('#')
        .hexColors()
        .build();

    private Text() {
    }

    static Component legacy(String text) {
        return LEGACY.deserialize(text);
    }

    /**
     * Texte & dont certaines variables sont remplacées par des composants (pseudo, raison d'un refus, bouton) : leurs
     * caractères ne sont jamais lus comme des codes de couleur.
     */
    static Component render(String text, Map<String, Component> components) {
        Component result = LEGACY.deserialize(text);
        for (Map.Entry<String, Component> entry : components.entrySet()) {
            if (text.contains(entry.getKey())) {
                result = result.replaceText(TextReplacementConfig.builder()
                    .matchLiteral(entry.getKey())
                    .replacement(entry.getValue())
                    .build());
            }
        }
        return result;
    }

    /** Texte brut d'un composant, sur une ligne, coupé à {@code max} caractères. */
    static String plain(Component component, int max) {
        String text = PlainTextComponentSerializer.plainText().serialize(component).replaceAll("\\s+", " ").trim();
        return text.length() > max ? text.substring(0, max - 1) + "…" : text;
    }
}
