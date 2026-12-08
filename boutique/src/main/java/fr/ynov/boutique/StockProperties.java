package fr.ynov.boutique;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Reglages des appels vers le serveur de stock.
 *
 * @param delaiAppel              delai maximal d'un appel unaire
 * @param delaiFlux               delai maximal d'un appel en flux (hors pauses de demonstration)
 * @param pauseEntreReservations  pause entre deux demandes envoyees dans le flux de reservations
 */
@ConfigurationProperties("boutique.stock")
public record StockProperties(
        @DefaultValue("2s") Duration delaiAppel,
        @DefaultValue("15s") Duration delaiFlux,
        @DefaultValue("0ms") Duration pauseEntreReservations) {
}
