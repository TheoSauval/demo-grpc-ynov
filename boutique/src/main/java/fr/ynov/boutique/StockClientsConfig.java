package fr.ynov.boutique;

import fr.ynov.stock.grpc.StockServiceGrpc;
import net.devh.boot.grpc.client.inject.GrpcClient;
import net.devh.boot.grpc.client.inject.GrpcClientBean;
import org.springframework.context.annotation.Configuration;

/**
 * Declare les deux clients du serveur "stock" comme des beans, pour pouvoir les injecter par constructeur.
 * Le client "bloquant" attend chaque reponse ; le client "asynchrone" est indispensable des que c'est le client
 * qui envoie un flux.
 */
@Configuration(proxyBeanMethods = false)
@GrpcClientBean(clazz = StockServiceGrpc.StockServiceBlockingStub.class, beanName = "stockBloquant",
        client = @GrpcClient("stock"))
@GrpcClientBean(clazz = StockServiceGrpc.StockServiceStub.class, beanName = "stockAsynchrone",
        client = @GrpcClient("stock"))
public class StockClientsConfig {
}
