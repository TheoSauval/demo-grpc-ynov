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
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import net.devh.boot.grpc.server.service.GrpcService;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Faux serveur de stock, servi en memoire pendant les tests de la boutique. Pilotable : latence, panne. */
@GrpcService
public class FauxServeurStock extends StockServiceGrpc.StockServiceImplBase {

    /** Reference qui fait echouer l'echange de reservations cote serveur. */
    static final String PANNE = "PANNE";

    volatile Duration latence = Duration.ZERO;
    final AtomicInteger appels = new AtomicInteger();

    void reinitialiser() {
        latence = Duration.ZERO;
        appels.set(0);
    }

    @Override
    public void verifierStock(DemandeStock demande, StreamObserver<ReponseStock> reponse) {
        appels.incrementAndGet();
        Attente.pause(latence);
        if (!demande.getReference().equals("ECRAN-04")) {
            reponse.onError(Status.NOT_FOUND.withDescription("Reference inconnue : " + demande.getReference())
                    .asRuntimeException());
            return;
        }
        reponse.onNext(ReponseStock.newBuilder().setReference("ECRAN-04").setQuantiteDisponible(4)
                .setDisponible(demande.getQuantite() <= 4).build());
        reponse.onCompleted();
    }

    @Override
    public void listerProduits(FiltreProduits filtre, StreamObserver<Produit> reponse) {
        appels.incrementAndGet();
        for (String reference : List.of("ECRAN-03", "ECRAN-04")) {
            reponse.onNext(Produit.newBuilder().setReference(reference).setNom("Ecran").setCategorie("ecrans").build());
        }
        reponse.onCompleted();
    }

    @Override
    public StreamObserver<Comptage> enregistrerInventaire(StreamObserver<BilanInventaire> reponse) {
        appels.incrementAndGet();
        return new StreamObserver<>() {
            private int recus;

            @Override
            public void onNext(Comptage comptage) {
                recus++;
            }

            @Override
            public void onError(Throwable t) {
            }

            @Override
            public void onCompleted() {
                reponse.onNext(BilanInventaire.newBuilder().setReferencesComptees(recus).build());
                reponse.onCompleted();
            }
        };
    }

    @Override
    public StreamObserver<DemandeReservation> reserverEnDirect(StreamObserver<ReponseReservation> reponse) {
        appels.incrementAndGet();
        return new StreamObserver<>() {
            private boolean coupe;

            @Override
            public void onNext(DemandeReservation demande) {
                if (coupe) {
                    return;
                }
                if (demande.getReference().equals(PANNE)) {
                    coupe = true;
                    reponse.onError(Status.INTERNAL.withDescription("panne simulee").asRuntimeException());
                    return;
                }
                reponse.onNext(ReponseReservation.newBuilder().setReference(demande.getReference())
                        .setAcceptee(true).setStockRestant(1).build());
            }

            @Override
            public void onError(Throwable t) {
            }

            @Override
            public void onCompleted() {
                if (!coupe) {
                    reponse.onCompleted();
                }
            }
        };
    }
}
