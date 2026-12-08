package fr.ynov.stock;

import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Les articles et leur stock, en memoire. Aucune notion de gRPC ici. */
@Component
public class Entrepot {

    public record Article(String reference, String nom, String categorie) {
    }

    /** Resultat d'une reservation : le stock restant est lu dans la meme operation que la reservation. */
    public record Reservation(boolean acceptee, int stockRestant, String motif) {
    }

    private final Map<String, Article> articles = new LinkedHashMap<>();
    private final Map<String, Integer> stocks = new LinkedHashMap<>();

    public Entrepot() {
        ajouter("CLAVIER-01", "Clavier mecanique", "peripheriques", 50);
        ajouter("SOURIS-02", "Souris sans fil", "peripheriques", 200);
        ajouter("ECRAN-03", "Ecran 27 pouces", "ecrans", 0);
        ajouter("ECRAN-04", "Ecran 34 pouces incurve", "ecrans", 4);
        ajouter("CASQUE-05", "Casque audio", "audio", 30);
    }

    private void ajouter(String reference, String nom, String categorie, int stock) {
        articles.put(reference, new Article(reference, nom, categorie));
        stocks.put(reference, stock);
    }

    /** Les articles ne changent jamais apres la construction : lecture sans verrou. */
    public Collection<Article> articles() {
        return articles.values();
    }

    public Optional<Article> article(String reference) {
        return Optional.ofNullable(articles.get(reference));
    }

    /** Le stock d'une reference ; 0 si elle est inconnue. */
    public synchronized int stock(String reference) {
        return stocks.getOrDefault(reference, 0);
    }

    /**
     * Retire la quantite du stock si elle est disponible. La verification, le retrait et la lecture du stock
     * restant se font sous le meme verrou : deux reservations simultanees ne peuvent pas rendre le stock negatif,
     * et le stock renvoye est bien celui qui suit cette reservation.
     */
    public synchronized Reservation reserver(String reference, int quantite) {
        if (!articles.containsKey(reference)) {
            return new Reservation(false, 0, "reference inconnue");
        }
        int enStock = stock(reference);
        if (quantite <= 0) {
            return new Reservation(false, enStock, "quantite invalide");
        }
        if (quantite > enStock) {
            return new Reservation(false, enStock, "stock insuffisant");
        }
        stocks.put(reference, enStock - quantite);
        return new Reservation(true, enStock - quantite, "");
    }
}
