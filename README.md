# Démo gRPC — serveur de stock et boutique

Deux applications Spring Boot 3.5 (Java 17) qui communiquent en gRPC, avec les quatre types d'appel :

| Projet | Rôle | Port |
|---|---|---|
| `stock-proto` | Contrat `stock.proto`, compilé **une seule fois** et partagé | — |
| `serveur-stock` | Serveur gRPC `StockService` | 9190 (gRPC) |
| `boutique` | API HTTP qui appelle le serveur de stock en gRPC | 8190 (HTTP) |

| HTTP (boutique) | rpc | Type d'appel |
|---|---|---|
| `GET /stock/{reference}?quantite=1` | `VerifierStock` | unaire |
| `GET /produits?categorie=ecrans` | `ListerProduits` | flux serveur |
| `POST /inventaire` `[{"reference":"CLAVIER-01","quantiteComptee":50}]` | `EnregistrerInventaire` | flux client |
| `POST /reservations` `[{"reference":"ECRAN-04","quantite":3}]` | `ReserverEnDirect` | flux bidirectionnel |

## Build, tests, lancement

```bash
mvn verify                                   # à la racine : contrat, serveur, boutique, 19 tests
java -jar serveur-stock/target/serveur-stock-1.0.0.jar
java -jar boutique/target/boutique-1.0.0.jar
curl 'localhost:8190/produits?categorie=ecrans'
```

Les tests sont des tests d'intégration sans port réseau ni autre application à démarrer : serveur et client gRPC
sont reliés en mémoire (`in-process`). La boutique est testée via son API HTTP contre un faux serveur de stock
pilotable (latence, panne), puis avec un serveur absent.

Réglages (`application.properties`) : `boutique.stock.delai-appel` (2 s), `boutique.stock.delai-flux` (15 s),
`grpc.client.stock.address`, et les pauses de démonstration `stock.demo.pause-entre-produits` (500 ms) et
`boutique.stock.pause-entre-reservations` (300 ms) ; mettre `0ms` pour les désactiver.

## Problèmes relevés et corrigés

Constatés en lançant la démo d'origine :

| Problème | Avant | Après |
|---|---|---|
| Serveur de stock arrêté, `POST /reservations` | **200 `[]`** (l'erreur était ignorée) | 503 |
| Serveur arrêté, `GET /stock`, `POST /inventaire` | 500 + trace dans les logs | 503 `application/problem+json` |
| Serveur qui ne répond plus | requête HTTP bloquée sans fin (aucune deadline) | 504 après le délai configuré |
| Référence inconnue | `quantiteDisponible: 0` | 404 (`NOT_FOUND`) |
| `quantite=0` ou négative sur un stock vide | `disponible: true` | 400 |
| Corps `[null]`, quantités négatives, liste vide | 500 (NullPointerException) ou accepté | 400 avec la liste des champs en cause |
| Inventaire : même référence comptée deux fois | comptée deux fois, écart en double | dernier comptage retenu |
| Réservation `quantite=-1` ou référence inconnue | motif « stock insuffisant » | « quantite invalide », « reference inconnue » |
| `stockRestant` d'une réservation | lu après coup : pouvait inclure la réservation d'un autre client | lu sous le même verrou que la réservation |
| `ListerProduits` annulé par le client | le serveur continuait d'envoyer | arrêt dès l'annulation |
| Filtre de catégorie | sensible à la casse (`Ecrans` → rien) | insensible à la casse |
| `stock.proto` | copié dans les deux projets (risque de divergence) | module `stock-proto` unique |
| Injection des clients gRPC | par champ (`@GrpcClient` sur un champ privé) | beans `@GrpcClientBean`, injection par constructeur |
| Bean Validation | absente (avertissement au démarrage) | `spring-boot-starter-validation` |
| Tests | aucun | 19 tests d'intégration |

Les erreurs gRPC sont traduites en HTTP par `GestionnaireErreurs` : `INVALID_ARGUMENT` → 400, `NOT_FOUND` → 404,
`FAILED_PRECONDITION` → 409, `UNAVAILABLE` → 503, `DEADLINE_EXCEEDED` → 504, autres → 502. Le code gRPC est
renvoyé dans `codeGrpc`.

## Limites connues

- `net.devh:grpc-spring-boot-starter` 3.1.0 est sa dernière version : le projet n'évolue plus et embarque
  grpc 1.63. Il fonctionne avec Spring Boot 3.5, mais une évolution vers Spring gRPC (`org.springframework.grpc`,
  intégré nativement à Spring Boot 4) est à prévoir.
- Le canal est en clair (`plaintext`), ce qui suffit pour une démo locale ; TLS est indispensable en dehors.
- Les pauses de démonstration bloquent un thread (côté serveur et côté HTTP) : c'est voulu pour voir les flux,
  désactivez-les hors démo.
