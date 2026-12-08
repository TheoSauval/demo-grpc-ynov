package fr.ynov.boutique;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Traduit les erreurs gRPC du serveur de stock en reponses HTTP (RFC 9457) au lieu d'un 500 generique.
 * Les erreurs de validation des requetes HTTP (400) sont gerees par la classe parente.
 */
@RestControllerAdvice
public class GestionnaireErreurs extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GestionnaireErreurs.class);

    @ExceptionHandler(StatusRuntimeException.class)
    public ProblemDetail erreurGrpc(StatusRuntimeException erreur) {
        Status status = erreur.getStatus();
        HttpStatus http = switch (status.getCode()) {
            case INVALID_ARGUMENT, OUT_OF_RANGE -> HttpStatus.BAD_REQUEST;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case ALREADY_EXISTS, ABORTED, FAILED_PRECONDITION -> HttpStatus.CONFLICT;
            case RESOURCE_EXHAUSTED -> HttpStatus.TOO_MANY_REQUESTS;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case DEADLINE_EXCEEDED -> HttpStatus.GATEWAY_TIMEOUT;
            default -> HttpStatus.BAD_GATEWAY;
        };
        // Les erreurs "metier" du serveur sont montrees au client ; les pannes techniques restent dans les logs.
        String detail = switch (http) {
            case BAD_REQUEST, NOT_FOUND, CONFLICT -> status.getDescription();
            case SERVICE_UNAVAILABLE -> "Le serveur de stock est indisponible";
            case GATEWAY_TIMEOUT -> "Le serveur de stock n'a pas repondu a temps";
            default -> "Erreur lors de l'appel au serveur de stock";
        };
        if (http.is5xxServerError()) {
            log.warn("Appel gRPC au serveur de stock en echec : {}", status);
        }
        ProblemDetail probleme = ProblemDetail.forStatusAndDetail(http, detail);
        probleme.setProperty("codeGrpc", status.getCode().name());
        return probleme;
    }

    /** Requete HTTP invalide : on liste les champs en cause au lieu d'un simple "Validation failure". */
    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(HandlerMethodValidationException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<String> erreurs = ex.getParameterValidationResults().stream()
                .flatMap(resultat -> resultat.getResolvableErrors().stream()
                        .map(erreur -> champ(resultat.getMethodParameter().getParameterName(), resultat.getContainerIndex(),
                                erreur) + " : " + erreur.getDefaultMessage()))
                .toList();
        ProblemDetail probleme = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Requete invalide");
        probleme.setProperty("erreurs", erreurs);
        return ResponseEntity.badRequest().body(probleme);
    }

    private static String champ(String parametre, Integer index, MessageSourceResolvable erreur) {
        String nom = index != null ? parametre + "[" + index + "]" : parametre;
        return erreur instanceof FieldError champ ? nom + "." + champ.getField() : nom;
    }
}
