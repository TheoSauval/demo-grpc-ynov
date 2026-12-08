package fr.ynov.boutique;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Le serveur de stock est absent : la boutique doit repondre 503, jamais 500 ni un faux succes. */
@SpringBootTest(properties = {
        "grpc.server.port=-1",
        "grpc.client.stock.address=in-process:serveur-absent",
        "boutique.stock.pause-entre-reservations=0ms"
})
@AutoConfigureMockMvc
class BoutiqueSansServeurTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void appelUnaireDonne503() throws Exception {
        mvc.perform(get("/stock/ECRAN-04"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.codeGrpc").value("UNAVAILABLE"));
    }

    @Test
    void reservationsDonnent503AuLieuDUneListeVideEn200() throws Exception {
        mvc.perform(post("/reservations").contentType(MediaType.APPLICATION_JSON)
                        .content("[{\"reference\":\"ECRAN-04\",\"quantite\":1}]"))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void inventaireDonne503() throws Exception {
        mvc.perform(post("/inventaire").contentType(MediaType.APPLICATION_JSON)
                        .content("[{\"reference\":\"ECRAN-04\",\"quantiteComptee\":1}]"))
                .andExpect(status().isServiceUnavailable());
    }
}
