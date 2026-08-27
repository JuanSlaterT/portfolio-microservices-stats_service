package com.juandiego.stats_service.resilience;

import java.net.http.HttpClient;

import org.springframework.http.client.JdkClientHttpRequestFactory;

public final class ProviderHttpRequestFactory {

    private ProviderHttpRequestFactory() {
    }

    public static JdkClientHttpRequestFactory create(ProviderResilienceProperties properties) {
        properties.validate();
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.getConnectTimeout())
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.getReadTimeout());
        return requestFactory;
    }
}
