package fr.ynov.boutique;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Tests d'integration de la boutique : vraie API HTTP (MockMvc), vrais appels gRPC vers un faux serveur de stock
 * servi en memoire (in-process). Aucun port reseau, aucun autre service a demarrer.
 */
@SpringBootTest(properties = {
        "grpc.server.port=-1",
        "grpc.server.in-process-name=test",
        "grpc.client.stock.address=in-process:test",
        "boutique.stock.delai-appel=300ms",
        "boutique.stock.delai-flux=2s",
        "boutique.stock.pause-entre-reservations=0ms"
})
@AutoConfigureMockMvc
class BoutiqueApiTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private FauxServeurStock serveur;

    @BeforeEach
    void reinitialiser() {
        serveur.reinitialiser();
    }

    @Test
    void stockRenvoieLaDisponibilite() throws Exception {
        mvc.perform(get("/stock/ECRAN-04").param("quantite", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quantiteDisponible").value(4))
                .andExpect(jsonPath("$.disponible").value(true));
    }

    @Test
    void referenceInconnueDonne404AuLieuDe500() throws Exception {
        mvc.perform(get("/stock/INCONNU"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.codeGrpc").value("NOT_FOUND"))
                .andExpect(jsonPath("$.trace").doesNotExist());
    }

    @Test
    void quantiteInvalideEstRefuseeSansAppelerLeServeur() throws Exception {
        mvc.perform(get("/stock/ECRAN-04").param("quantite", "0")).andExpect(status().isBadRequest());
        mvc.perform(get("/stock/ECRAN-04").param("quantite", "-5")).andExpect(status().isBadRequest());
        assertThat(serveur.appels).hasValue(0);
    }

    @Test
    void serveurTropLentDonne504ApresLeDelai() throws Exception {
        serveur.latence = Duration.ofSeconds(2);
        long debut = System.nanoTime();

        mvc.perform(get("/stock/ECRAN-04"))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.codeGrpc").value("DEADLINE_EXCEEDED"));

        assertThat(Duration.ofNanos(System.nanoTime() - debut)).isLessThan(Duration.ofMillis(1500));
    }

    @Test
    void produitsRecoitTousLesMessagesDuFlux() throws Exception {
        mvc.perform(get("/produits").param("categorie", "ecrans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].reference", contains("ECRAN-03", "ECRAN-04")));
    }

    @Test
    void inventaireEnvoieLeFluxEtRenvoieLeBilan() throws Exception {
        postJson("/inventaire", "[{\"reference\":\"A\",\"quantiteComptee\":1},{\"reference\":\"B\",\"quantiteComptee\":0}]")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.referencesComptees").value(2));
    }

    @Test
    void corpsInvalidesDonnent400AuLieuDe500() throws Exception {
        postJson("/inventaire", "[]").andExpect(status().isBadRequest());
        postJson("/inventaire", "[null]").andExpect(status().isBadRequest());
        postJson("/inventaire", "[{\"reference\":\"A\",\"quantiteComptee\":-3}]")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.erreurs[0]", containsString("comptages[0].quantiteComptee")));
        postJson("/reservations", "[null]").andExpect(status().isBadRequest());
        postJson("/reservations", "[{\"reference\":\"\",\"quantite\":1}]").andExpect(status().isBadRequest());
        postJson("/reservations", "[{\"reference\":\"A\",\"quantite\":0}]").andExpect(status().isBadRequest());
        assertThat(serveur.appels).hasValue(0);
    }

    @Test
    void reservationsRenvoientUneReponseParDemande() throws Exception {
        postJson("/reservations", "[{\"reference\":\"A\",\"quantite\":1},{\"reference\":\"B\",\"quantite\":2}]")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].reference", contains("A", "B")));
    }

    @Test
    void panneDuServeurPendantLesReservationsNEstPlusMasqueeParUn200() throws Exception {
        postJson("/reservations", "[{\"reference\":\"A\",\"quantite\":1},{\"reference\":\"PANNE\",\"quantite\":1}]")
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.codeGrpc").value("INTERNAL"))
                .andExpect(jsonPath("$.detail", containsString("serveur de stock")));
    }

    private ResultActions postJson(String url, String json) throws Exception {
        return mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(json));
    }
}
