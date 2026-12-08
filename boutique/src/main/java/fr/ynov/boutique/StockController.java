package fr.ynov.boutique;

import fr.ynov.stock.grpc.BilanInventaire;
import fr.ynov.stock.grpc.Comptage;
import fr.ynov.stock.grpc.DemandeReservation;
import fr.ynov.stock.grpc.DemandeStock;
import fr.ynov.stock.grpc.FiltreProduits;
import fr.ynov.stock.grpc.Produit;
import fr.ynov.stock.grpc.ReponseReservation;
import fr.ynov.stock.grpc.ReponseStock;
import fr.ynov.stock.grpc.StockServiceGrpc;
import io.grpc.stub.StreamObserver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * L'API HTTP de la boutique. Chaque adresse declenche un appel gRPC vers le serveur de stock.
 * Tout appel a une deadline : si le serveur ne repond pas a temps, l'appel est abandonne (HTTP 504) au lieu
 * de bloquer la requete HTTP indefiniment. Les erreurs gRPC sont traduites par {@link GestionnaireErreurs}.
 */
@RestController
public class StockController {

    /** Ce que la boutique renvoie en JSON a son propre client. */
    public record StockVu(String reference, int quantiteDisponible, boolean disponible) {
    }

    public record ProduitVu(String reference, String nom, String categorie, int stock) {
    }

    public record ComptageEnvoye(@NotBlank @Size(max = 64) String reference,
                                 @NotNull @PositiveOrZero Integer quantiteComptee) {
    }

    public record BilanVu(int referencesComptees, int ecarts, List<String> referencesEnEcart) {
    }

    public record ReservationDemandee(@NotBlank @Size(max = 64) String reference,
                                      @NotNull @Positive Integer quantite) {
    }

    public record ReservationVue(String reference, boolean acceptee, int stockRestant, String motif) {
    }

    private static final Logger log = LoggerFactory.getLogger(StockController.class);

    /** Marge laissee a la deadline gRPC pour se declencher avant notre propre garde-fou. */
    private static final long MARGE_MS = 1_000;

    private final StockServiceGrpc.StockServiceBlockingStub stock;
    private final StockServiceGrpc.StockServiceStub stockAsync;
    private final StockProperties reglages;

    public StockController(StockServiceGrpc.StockServiceBlockingStub stockBloquant,
                           StockServiceGrpc.StockServiceStub stockAsynchrone, StockProperties reglages) {
        this.stock = stockBloquant;
        this.stockAsync = stockAsynchrone;
        this.reglages = reglages;
    }

    /** Appel unaire : on appelle la methode distante comme une methode locale, et on attend la reponse. */
    @GetMapping("/stock/{reference}")
    public StockVu stock(@PathVariable @NotBlank @Size(max = 64) String reference,
                         @RequestParam(defaultValue = "1") @Min(1) @Max(1_000_000) int quantite) {
        ReponseStock reponse = stock.withDeadlineAfter(reglages.delaiAppel().toMillis(), TimeUnit.MILLISECONDS)
                .verifierStock(DemandeStock.newBuilder()
                        .setReference(reference)
                        .setQuantite(quantite)
                        .build());
        return new StockVu(reponse.getReference(), reponse.getQuantiteDisponible(), reponse.getDisponible());
    }

    /** Flux serveur : l'appel renvoie un iterateur ; chaque next() attend le message suivant du serveur. */
    @GetMapping("/produits")
    public List<ProduitVu> produits(@RequestParam(defaultValue = "") @Size(max = 64) String categorie) {
        Iterator<Produit> flux = stock.withDeadlineAfter(reglages.delaiFlux().toMillis(), TimeUnit.MILLISECONDS)
                .listerProduits(FiltreProduits.newBuilder().setCategorie(categorie).build());

        List<ProduitVu> recus = new ArrayList<>();
        while (flux.hasNext()) {
            Produit produit = flux.next();
            log.info("ListerProduits : recu {}", produit.getReference());
            recus.add(new ProduitVu(produit.getReference(), produit.getNom(), produit.getCategorie(), produit.getStock()));
        }
        log.info("ListerProduits : le serveur a termine, {} produits recus", recus.size());
        return recus;
    }

    /** Flux client : on envoie les comptages un par un, puis on signale la fin ; le bilan arrive alors. */
    @PostMapping("/inventaire")
    public BilanVu inventaire(@RequestBody @NotEmpty @Size(max = 1000) List<@NotNull @Valid ComptageEnvoye> comptages) {
        CompletableFuture<BilanInventaire> bilanRecu = new CompletableFuture<>();
        Duration delai = reglages.delaiFlux();

        // 1. On ouvre l'appel en donnant l'objet qui recevra la reponse du serveur
        StreamObserver<Comptage> envoi = stockAsync.withDeadlineAfter(delai.toMillis(), TimeUnit.MILLISECONDS)
                .enregistrerInventaire(new StreamObserver<>() {
                    @Override
                    public void onNext(BilanInventaire bilan) {
                        bilanRecu.complete(bilan);
                    }

                    @Override
                    public void onError(Throwable erreur) {
                        bilanRecu.completeExceptionally(erreur);
                    }

                    @Override
                    public void onCompleted() {
                    }
                });

        // 2. On envoie les messages (inutile de continuer si le serveur a deja repondu par une erreur)
        for (ComptageEnvoye comptage : comptages) {
            if (bilanRecu.isDone()) {
                break;
            }
            log.info("EnregistrerInventaire : envoi de {} = {}", comptage.reference(), comptage.quantiteComptee());
            envoi.onNext(Comptage.newBuilder()
                    .setReference(comptage.reference())
                    .setQuantiteComptee(comptage.quantiteComptee())
                    .build());
        }

        // 3. On dit au serveur qu'on a fini, et on attend sa reponse (ou son erreur)
        envoi.onCompleted();
        BilanInventaire bilan = Attente.resultat(bilanRecu, delai.toMillis() + MARGE_MS);
        return new BilanVu(bilan.getReferencesComptees(), bilan.getEcarts(), bilan.getReferencesEnEcartList());
    }

    /** Flux bidirectionnel : on envoie des demandes pendant que les reponses arrivent. */
    @PostMapping("/reservations")
    public List<ReservationVue> reserver(
            @RequestBody @NotEmpty @Size(max = 100) List<@NotNull @Valid ReservationDemandee> demandes) {
        List<ReservationVue> reponses = new CopyOnWriteArrayList<>();
        CompletableFuture<Void> termine = new CompletableFuture<>();
        Duration pause = reglages.pauseEntreReservations();
        // La deadline couvre les pauses de demonstration en plus du delai normal d'un flux
        long delaiMs = reglages.delaiFlux().toMillis() + pause.toMillis() * demandes.size();

        StreamObserver<DemandeReservation> envoi = stockAsync.withDeadlineAfter(delaiMs, TimeUnit.MILLISECONDS)
                .reserverEnDirect(new StreamObserver<>() {
                    @Override
                    public void onNext(ReponseReservation reponse) {
                        log.info("ReserverEnDirect : <- reponse pour {} : {}", reponse.getReference(),
                                reponse.getAcceptee() ? "acceptee" : "refusee");
                        reponses.add(new ReservationVue(reponse.getReference(), reponse.getAcceptee(),
                                reponse.getStockRestant(), reponse.getMotif()));
                    }

                    @Override
                    public void onError(Throwable erreur) {
                        // Auparavant ignoree : la boutique renvoyait 200 avec une liste vide ou partielle
                        termine.completeExceptionally(erreur);
                    }

                    @Override
                    public void onCompleted() {
                        termine.complete(null);
                    }
                });

        for (ReservationDemandee demande : demandes) {
            if (termine.isDone()) {
                break;   // le serveur a deja coupe l'echange (erreur) : on arrete d'envoyer
            }
            log.info("ReserverEnDirect : -> demande de {} x {}", demande.quantite(), demande.reference());
            envoi.onNext(DemandeReservation.newBuilder()
                    .setReference(demande.reference())
                    .setQuantite(demande.quantite())
                    .build());
            Attente.pause(pause);   // pour voir les reponses arriver entre deux demandes
        }
        envoi.onCompleted();
        Attente.resultat(termine, delaiMs + MARGE_MS);
        return List.copyOf(reponses);
    }
}
