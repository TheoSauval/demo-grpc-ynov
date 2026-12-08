package fr.ynov.boutique;

import io.grpc.Status;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Attente du resultat d'un appel gRPC asynchrone, en remontant l'erreur gRPC d'origine. */
final class Attente {

    private Attente() {
    }

    static <T> T resultat(CompletableFuture<T> futur, long delaiMs) {
        try {
            return futur.get(delaiMs, TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;   // StatusRuntimeException : traduite en code HTTP par GestionnaireErreurs
            }
            throw Status.UNKNOWN.withCause(e.getCause()).asRuntimeException();
        } catch (TimeoutException e) {
            throw Status.DEADLINE_EXCEEDED.withDescription("Pas de reponse du serveur de stock").asRuntimeException();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw Status.CANCELLED.withDescription("Attente interrompue").asRuntimeException();
        }
    }

    static void pause(Duration duree) {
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
