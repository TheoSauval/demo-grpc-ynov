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
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import net.devh.boot.grpc.client.inject.GrpcClient;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Tests d'integration : le vrai service, servi en memoire (in-process), sans port reseau.
 * Le contexte est recree apres chaque test pour repartir du stock initial.
 */
@SpringBootTest(properties = {
        "grpc.server.port=-1",
        "grpc.server.in-process-name=test",
        "grpc.client.test.address=in-process:test",
        "stock.demo.pause-entre-produits=0ms"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class StockGrpcServiceTest {

    @GrpcClient("test")
    private StockServiceGrpc.StockServiceBlockingStub stock;

    @GrpcClient("test")
    private StockServiceGrpc.StockServiceStub stockAsync;

    @Autowired
    private Entrepot entrepot;

    @Test
    void verifierStockIndiqueLaDisponibilite() {
        ReponseStock reponse = stock.verifierStock(demande("ECRAN-04", 5));
        assertThat(reponse.getQuantiteDisponible()).isEqualTo(4);
        assertThat(reponse.getDisponible()).isFalse();
        assertThat(stock.verifierStock(demande("ECRAN-04", 4)).getDisponible()).isTrue();
    }

    @Test
    void verifierStockRefuseLesDemandesIncoherentes() {
        assertCode(() -> stock.verifierStock(demande("ECRAN-03", 0)), Status.Code.INVALID_ARGUMENT);
        assertCode(() -> stock.verifierStock(demande("ECRAN-03", -5)), Status.Code.INVALID_ARGUMENT);
        assertCode(() -> stock.verifierStock(demande(" ", 1)), Status.Code.INVALID_ARGUMENT);
        assertCode(() -> stock.verifierStock(demande("INCONNU", 1)), Status.Code.NOT_FOUND);
    }

    @Test
    void listerProduitsFiltreParCategorieSansTenirCompteDeLaCasse() {
        List<String> references = new ArrayList<>();
        stock.listerProduits(FiltreProduits.newBuilder().setCategorie("Ecrans").build())
                .forEachRemaining(p -> references.add(p.getReference()));
        assertThat(references).containsExactly("ECRAN-03", "ECRAN-04");

        List<Produit> tous = new ArrayList<>();
        stock.listerProduits(FiltreProduits.getDefaultInstance()).forEachRemaining(tous::add);
        assertThat(tous).hasSize(5);
    }

    @Test
    void inventaireCompteChaqueReferenceUneFoisAvecLeDernierComptage() throws Exception {
        BilanInventaire bilan = inventaire(comptage("CLAVIER-01", 49), comptage("CLAVIER-01", 50),
                comptage("SOURIS-02", 199)).get(5, TimeUnit.SECONDS);

        assertThat(bilan.getReferencesComptees()).isEqualTo(2);
        assertThat(bilan.getEcarts()).isEqualTo(1);
        assertThat(bilan.getReferencesEnEcartList()).containsExactly("SOURIS-02");
    }

    @Test
    void inventaireAvecUneQuantiteNegativeEstRefuse() {
        assertThat(inventaire(comptage("CLAVIER-01", 50), comptage("SOURIS-02", -3)))
                .failsWithin(5, TimeUnit.SECONDS)
                .withThrowableThat().havingCause()
                .isInstanceOfSatisfying(StatusRuntimeException.class,
                        e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT));
    }

    @Test
    void reservationsEnDirectRepondentAChaqueDemandeAvecLeBonMotif() throws Exception {
        List<ReponseReservation> reponses = reserver(reservation("ECRAN-04", 3), reservation("ECRAN-04", 3),
                reservation("ECRAN-04", -1), reservation("INCONNU", 1));

        assertThat(reponses).extracting(ReponseReservation::getAcceptee).containsExactly(true, false, false, false);
        assertThat(reponses).extracting(ReponseReservation::getMotif)
                .containsExactly("", "stock insuffisant", "quantite invalide", "reference inconnue");
        assertThat(reponses).extracting(ReponseReservation::getStockRestant).containsExactly(1, 1, 1, 0);
    }

    @Test
    void reservationsSimultaneesNeRendentJamaisLeStockNegatif() throws Exception {
        int clients = 30;
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        CountDownLatch depart = new CountDownLatch(1);
        List<Future<ReponseReservation>> resultats = new ArrayList<>();
        try {
            for (int i = 0; i < clients; i++) {
                resultats.add(pool.submit(() -> {
                    depart.await();
                    return reserver(reservation("ECRAN-04", 1)).get(0);
                }));
            }
            depart.countDown();
            List<Integer> restants = new ArrayList<>();
            int acceptees = 0;
            for (Future<ReponseReservation> resultat : resultats) {
                ReponseReservation r = resultat.get(10, TimeUnit.SECONDS);
                if (r.getAcceptee()) {
                    acceptees++;
                    restants.add(r.getStockRestant());
                }
            }
            assertThat(acceptees).isEqualTo(4);
            assertThat(restants).containsExactlyInAnyOrder(3, 2, 1, 0);
            assertThat(entrepot.stock("ECRAN-04")).isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    private CompletableFuture<BilanInventaire> inventaire(Comptage... comptages) {
        CompletableFuture<BilanInventaire> bilan = new CompletableFuture<>();
        StreamObserver<Comptage> envoi = stockAsync.enregistrerInventaire(new StreamObserver<>() {
            @Override
            public void onNext(BilanInventaire value) {
                bilan.complete(value);
            }

            @Override
            public void onError(Throwable t) {
                bilan.completeExceptionally(t);
            }

            @Override
            public void onCompleted() {
            }
        });
        for (Comptage comptage : comptages) {
            envoi.onNext(comptage);
        }
        envoi.onCompleted();
        return bilan;
    }

    private List<ReponseReservation> reserver(DemandeReservation... demandes) throws Exception {
        List<ReponseReservation> reponses = new CopyOnWriteArrayList<>();
        CompletableFuture<Void> fin = new CompletableFuture<>();
        StreamObserver<DemandeReservation> envoi = stockAsync.reserverEnDirect(new StreamObserver<>() {
            @Override
            public void onNext(ReponseReservation value) {
                reponses.add(value);
            }

            @Override
            public void onError(Throwable t) {
                fin.completeExceptionally(t);
            }

            @Override
            public void onCompleted() {
                fin.complete(null);
            }
        });
        for (DemandeReservation demande : demandes) {
            envoi.onNext(demande);
        }
        envoi.onCompleted();
        fin.get(5, TimeUnit.SECONDS);
        return reponses;
    }

    private static void assertCode(ThrowingCallable appel, Status.Code code) {
        assertThatExceptionOfType(StatusRuntimeException.class).isThrownBy(appel)
                .satisfies(e -> assertThat(e.getStatus().getCode()).isEqualTo(code));
    }

    private static DemandeStock demande(String reference, int quantite) {
        return DemandeStock.newBuilder().setReference(reference).setQuantite(quantite).build();
    }

    private static Comptage comptage(String reference, int quantite) {
        return Comptage.newBuilder().setReference(reference).setQuantiteComptee(quantite).build();
    }

    private static DemandeReservation reservation(String reference, int quantite) {
        return DemandeReservation.newBuilder().setReference(reference).setQuantite(quantite).build();
    }
}
