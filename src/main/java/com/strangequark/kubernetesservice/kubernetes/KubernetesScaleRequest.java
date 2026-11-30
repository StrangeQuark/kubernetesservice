package com.strangequark.kubernetesservice.kubernetes;

/**
 * Request object for Kubernetes scale requests
 */
public class KubernetesScaleRequest extends KubernetesServiceRequest {
    /**
     * Desired replica count
     */
    private Integer replicas;

    /**
     * Get replica count
     */
    public Integer getReplicas() {
        return replicas;
    }

    /**
     * Set replica count
     */
    public void setReplicas(Integer replicas) {
        this.replicas = replicas;
    }
}
