package fr.ynov.stock;

import fr.ynov.stock.grpc.BilanInventaire;
import fr.ynov.stock.grpc.Comptage;
import fr.ynov.stock.grpc.DemandeReservation;
import fr.ynov.stock.grpc.DemandeStock;
import fr.ynov.stock.grpc.FiltreProduits;
import fr.ynov.stock.grpc.Produit;
import fr.ynov.stock.grpc.ReponseReservation;
import fr.ynov.stock.grpc.ReponseStock;
import fr.ynov.stock.grpc.StockServiceGrpc;
import io.grpc.Status;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import net.devh.boot.grpc.server.service.GrpcService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * L'implementation du service decrit dans stock.proto.
 * StockServiceImplBase est une classe generee : elle contient une methode par rpc.
 */
@GrpcService
public class StockGrpcService extends StockServiceGrpc.StockServiceImplBase {

    private static final Logger log = LoggerFactory.getLogger(StockGrpcService.class);

    private final Entrepot entrepot;

    private final Duration pauseEntreProduits;

    public StockGrpcService(Entrepot entrepot,
            @Value("${stock.demo.pause-entre-produits:0ms}") Duration pauseEntreProduits) {
        this.entrepot = entrepot;
        this.pauseEntreProduits = pauseEntreProduits;
    }

    /** Appel unaire : une demande arrive, on envoie une reponse (ou une erreur), puis on termine. */
    @Override
    public void verifierStock(DemandeStock demande, StreamObserver<ReponseStock> reponse) {
        String reference = demande.getReference().strip();
        if (reference.isEmpty()) {
            reponse.onError(invalide("La reference est obligatoire"));
            return;
        }
        if (demande.getQuantite() <= 0) {
            reponse.onError(invalide("La quantite doit etre strictement positive (recu " + demande.getQuantite() + ")"));
            return;
        }
        if (entrepot.article(reference).isEmpty()) {
            reponse.onError(Status.NOT_FOUND.withDescription("Reference inconnue : " + reference).asRuntimeException());
            return;
        }
        int enStock = entrepot.stock(reference);
        log.info("VerifierStock : {} x {} demandes, {} en stock", demande.getQuantite(), reference, enStock);

        reponse.onNext(ReponseStock.newBuilder()
                .setReference(reference)
                .setQuantiteDisponible(enStock)
                .setDisponible(enStock >= demande.getQuantite())
                .build());
        reponse.onCompleted();
    }

    /** Flux serveur : une demande arrive, on envoie plusieurs reponses, une par une, puis on termine. */
    @Override
    public void listerProduits(FiltreProduits filtre, StreamObserver<Produit> reponse) {
        ServerCallStreamObserver<Produit> appel = (ServerCallStreamObserver<Produit>) reponse;
        String categorie = filtre.getCategorie().strip();
        for (Entrepot.Article article : entrepot.articles()) {
            if (!categorie.isEmpty() && !categorie.equalsIgnoreCase(article.categorie())) {
                continue;
            }
            attendre(pauseEntreProduits);   // pour voir les produits arriver un par un
            if (appel.isCancelled()) {
                // Le client est parti (deadline depassee, annulation) : inutile de continuer a envoyer.
                log.info("ListerProduits : appel annule par le client, arret de l'envoi");
                return;
            }
            log.info("ListerProduits : envoi de {}", article.reference());
            reponse.onNext(Produit.newBuilder()
                    .setReference(article.reference())
                    .setNom(article.nom())
                    .setCategorie(article.categorie())
                    .setStock(entrepot.stock(article.reference()))
                    .build());
        }
        reponse.onCompleted();
    }

    /**
     * Flux client : le client envoie plusieurs messages, on repond une seule fois, a la fin.
     * On renvoie un objet qui sera appele a chaque message recu (jamais en parallele pour un meme appel).
     */
    @Override
    public StreamObserver<Comptage> enregistrerInventaire(StreamObserver<BilanInventaire> reponse) {
        return new StreamObserver<>() {
            /** Reference -> quantite comptee ; un nouveau comptage d'une meme reference remplace le precedent. */
            private final Map<String, Integer> comptages = new LinkedHashMap<>();
            private boolean enErreur;

            @Override
            public void onNext(Comptage comptage) {
                if (enErreur) {
                    return;
                }
                String reference = comptage.getReference().strip();
                if (reference.isEmpty() || comptage.getQuantiteComptee() < 0) {
                    enErreur = true;
                    reponse.onError(invalide("Comptage invalide (" + (comptages.size() + 1) + "e reference) : "
                            + "reference obligatoire et quantite >= 0"));
                    return;
                }
                log.info("EnregistrerInventaire : recu {} = {}", reference, comptage.getQuantiteComptee());
                comptages.put(reference, comptage.getQuantiteComptee());
            }

            @Override
            public void onError(Throwable erreur) {
                log.warn("EnregistrerInventaire : le client a interrompu l'envoi");
            }

            @Override
            public void onCompleted() {
                if (enErreur) {
                    return;
                }
                List<String> enEcart = comptages.entrySet().stream()
                        .filter(c -> c.getValue() != entrepot.stock(c.getKey()))
                        .map(Map.Entry::getKey)
                        .toList();
                log.info("EnregistrerInventaire : le client a fini, envoi du bilan");
                reponse.onNext(BilanInventaire.newBuilder()
                        .setReferencesComptees(comptages.size())
                        .setEcarts(enEcart.size())
                        .addAllReferencesEnEcart(enEcart)
                        .build());
                reponse.onCompleted();
            }
        };
    }

    /** Flux bidirectionnel : a chaque demande recue, on repond tout de suite, sans attendre la suivante. */
    @Override
    public StreamObserver<DemandeReservation> reserverEnDirect(StreamObserver<ReponseReservation> reponse) {
        return new StreamObserver<>() {

            @Override
            public void onNext(DemandeReservation demande) {
                String reference = demande.getReference().strip();
                Entrepot.Reservation resultat = entrepot.reserver(reference, demande.getQuantite());
                log.info("ReserverEnDirect : {} x {} -> {} (reste {})", demande.getQuantite(), reference,
                        resultat.acceptee() ? "acceptee" : "refusee : " + resultat.motif(), resultat.stockRestant());
                reponse.onNext(ReponseReservation.newBuilder()
                        .setReference(reference)
                        .setAcceptee(resultat.acceptee())
                        .setStockRestant(resultat.stockRestant())
                        .setMotif(resultat.motif())
                        .build());
            }

            @Override
            public void onError(Throwable erreur) {
                log.warn("ReserverEnDirect : le client a interrompu l'echange");
            }

            @Override
            public void onCompleted() {
                reponse.onCompleted();
            }
        };
    }

    private static RuntimeException invalide(String message) {
        return Status.INVALID_ARGUMENT.withDescription(message).asRuntimeException();
    }

    private static void attendre(Duration duree) {
        if (duree.isZero() || duree.isNegative()) {
            return;
        }
        try {
            Thread.sleep(duree.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
