package com.juandiego.stats_service.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;

import com.juandiego.stats_service.resilience.ProviderHttpRequestFactory;
import com.juandiego.stats_service.resilience.ProviderResiliencePolicy;
import com.juandiego.stats_service.resilience.ProviderResilienceProperties;

@Configuration(proxyBeanMethods = false)
public class ProviderResilienceConfiguration {

    public static final String OPGG_PROPERTIES = "opggResilienceProperties";
    public static final String OPGG_POLICY = "opggResiliencePolicy";
    public static final String OPGG_REST_CLIENT = "opggRestClient";
    public static final String HENRIKDEV_PROPERTIES = "henrikDevResilienceProperties";
    public static final String HENRIKDEV_POLICY = "henrikDevResiliencePolicy";
    public static final String HENRIKDEV_REST_CLIENT = "henrikDevRestClient";

    @Bean(OPGG_PROPERTIES)
    @ConfigurationProperties("services.opgg.resilience")
    ProviderResilienceProperties opggResilienceProperties() {
        return new ProviderResilienceProperties();
    }

    @Bean(HENRIKDEV_PROPERTIES)
    @ConfigurationProperties("services.henrikdev.resilience")
    ProviderResilienceProperties henrikDevResilienceProperties() {
        return new ProviderResilienceProperties();
    }

    @Bean(OPGG_POLICY)
    ProviderResiliencePolicy opggResiliencePolicy(
            @Qualifier(OPGG_PROPERTIES) ProviderResilienceProperties properties) {
        return new ProviderResiliencePolicy("opgg", properties);
    }

    @Bean(HENRIKDEV_POLICY)
    ProviderResiliencePolicy henrikDevResiliencePolicy(
            @Qualifier(HENRIKDEV_PROPERTIES) ProviderResilienceProperties properties) {
        return new ProviderResiliencePolicy("henrikdev", properties);
    }

    @Bean(OPGG_REST_CLIENT)
    RestClient opggRestClient(
            RestClient.Builder builder,
            @Value("${services.opgg.url}") String baseUrl,
            @Qualifier(OPGG_PROPERTIES) ProviderResilienceProperties properties) {
        return builder
                .baseUrl(baseUrl)
                .requestFactory(ProviderHttpRequestFactory.create(properties))
                .build();
    }

    @Bean(HENRIKDEV_REST_CLIENT)
    RestClient henrikDevRestClient(
            RestClient.Builder builder,
            @Value("${services.henrikdev.url}") String baseUrl,
            @Value("${services.henrikdev.api-key}") String apiKey,
            @Qualifier(HENRIKDEV_PROPERTIES) ProviderResilienceProperties properties) {
        return builder
                .baseUrl(baseUrl)
                .defaultHeader(HttpHeaders.AUTHORIZATION, apiKey)
                .requestFactory(ProviderHttpRequestFactory.create(properties))
                .build();
    }
}
