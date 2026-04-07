package com.ecom.observability.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "alert")
public class AlertAnalysisProperties {

    private Analysis analysis = new Analysis();
    private Loki loki = new Loki();
    private Prometheus prometheus = new Prometheus();
    private Grafana grafana = new Grafana();
    private Openai openai = new Openai();

    public Analysis getAnalysis() { return analysis; }
    public void setAnalysis(Analysis analysis) { this.analysis = analysis; }
    public Loki getLoki() { return loki; }
    public void setLoki(Loki loki) { this.loki = loki; }
    public Prometheus getPrometheus() { return prometheus; }
    public void setPrometheus(Prometheus prometheus) { this.prometheus = prometheus; }
    public Grafana getGrafana() { return grafana; }
    public void setGrafana(Grafana grafana) { this.grafana = grafana; }
    public Openai getOpenai() { return openai; }
    public void setOpenai(Openai openai) { this.openai = openai; }

    public static class Analysis {
        private boolean enabled = true;
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
    }

    public static class Loki {
        private String baseUrl = "http://loki:3100";
        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
    }

    public static class Prometheus {
        private String baseUrl = "http://prometheus:9090";
        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
    }

    public static class Grafana {
        private String baseUrl = "http://grafana:3000";
        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
    }

    public static class Openai {
        private String apiKey = "";
        private String model = "gpt-4o-mini";
        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey != null ? apiKey : ""; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model != null ? model : "gpt-4o-mini"; }
    }
}
