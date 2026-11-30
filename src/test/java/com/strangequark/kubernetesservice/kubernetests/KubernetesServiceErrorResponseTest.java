package com.strangequark.kubernetesservice.kubernetests;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.strangequark.kubernetesservice.kubernetes.KubernetesAutoscalingRequest;
import com.strangequark.kubernetesservice.kubernetes.KubernetesExposureRequest;
import com.strangequark.kubernetesservice.kubernetes.KubernetesScaleRequest;
import com.strangequark.kubernetesservice.kubernetes.KubernetesService;
import com.strangequark.kubernetesservice.kubernetes.KubernetesServiceRequest;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.api.model.ServiceBuilder;
import io.fabric8.kubernetes.api.model.apps.Deployment;
import io.fabric8.kubernetes.api.model.apps.DeploymentBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.MixedOperation;
import io.fabric8.kubernetes.client.dsl.NonNamespaceOperation;
import io.fabric8.kubernetes.client.dsl.Resource;
import io.fabric8.kubernetes.client.dsl.RollableScalableResource;
import io.fabric8.kubernetes.client.dsl.ServiceResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import javax.net.ssl.SSLHandshakeException;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Tests for Kubernetes service error responses
 */
class KubernetesServiceErrorResponseTest {
    private static final Path MANIFEST_DIRECTORY = Path.of("/manifests/authservice");

    private KubernetesClient kubernetesClient;
    private KubernetesService kubernetesService;
    private MockEnvironment environment;
    private MockedStatic<Files> files;
    private KubernetesScaleRequest scaleRequest;
    private KubernetesAutoscalingRequest autoscalingRequest;
    private KubernetesExposureRequest exposureRequest;
    private KubernetesServiceRequest serviceRequest;

    enum Operation {
        DEPLOY, SCALE, RESTART, STATUS, SERVICES, UNDEPLOY, ROLLBACK, AUTOSCALING, EXPOSURE
    }

    @BeforeEach
    void beforeEach() {
        kubernetesClient = mock(KubernetesClient.class, RETURNS_DEEP_STUBS);
        environment = new MockEnvironment();
        kubernetesService = new KubernetesService(kubernetesClient, environment);
        ReflectionTestUtils.setField(kubernetesService, "namespace", "msinit");
        ReflectionTestUtils.setField(kubernetesService, "cicdToken", "test-token");

        files = mockStatic(Files.class);
        files.when(() -> Files.isDirectory(MANIFEST_DIRECTORY)).thenReturn(true);

        mockNamespace(kubernetesClient.apps().deployments(), RollableScalableResource.class);
        mockNamespace(kubernetesClient.services(), ServiceResource.class);
        mockNamespace(kubernetesClient.secrets(), Resource.class);
        mockNamespace(kubernetesClient.configMaps(), Resource.class);
        mockNamespace(kubernetesClient.autoscaling().v2().horizontalPodAutoscalers(), Resource.class);
        mockNamespace(kubernetesClient.network().v1().ingresses(), Resource.class);
        when(kubernetesClient.secrets().inNamespace("msinit").withName("authservice-env").get())
                .thenReturn(new SecretBuilder().build());
        clearInvocations(kubernetesClient);

        serviceRequest = new KubernetesServiceRequest();
        serviceRequest.setServiceName("authservice");
        scaleRequest = new KubernetesScaleRequest();
        scaleRequest.setServiceName("authservice");
        scaleRequest.setReplicas(2);
        autoscalingRequest = new KubernetesAutoscalingRequest();
        autoscalingRequest.setServiceName("authservice");
        autoscalingRequest.setMinimumReplicas(1);
        autoscalingRequest.setMaximumReplicas(3);
        autoscalingRequest.setTargetCpuUtilization(80);
        exposureRequest = new KubernetesExposureRequest();
        exposureRequest.setServiceName("authservice");
        exposureRequest.setMode("disabled");
    }

    @AfterEach
    void afterEach() {
        files.close();
    }

    @ParameterizedTest
    @MethodSource("kubernetesHttpErrors")
    void kubernetesHttpStatusIsPreservedTest(Operation operation, int status) {
        failKubernetesCalls(new KubernetesClientException("private Kubernetes failure", status, null));

        ResponseEntity<?> response = invoke(operation, "test-token");

        assertEquals(status, response.getStatusCode().value());
        assertFalse(String.valueOf(response.getBody()).contains("private Kubernetes failure"));
    }

    static Stream<Arguments> kubernetesHttpErrors() {
        return Arrays.stream(Operation.values()).filter(operation -> operation != Operation.SERVICES)
                .flatMap(operation -> Stream.of(400, 401, 403, 404, 409, 422, 429, 500, 502, 503, 504)
                        .map(status -> Arguments.of(operation, status)));
    }

    @ParameterizedTest
    @EnumSource(value = Operation.class, names = "SERVICES", mode = EnumSource.Mode.EXCLUDE)
    void connectionFailureReturnsServiceUnavailableTest(Operation operation) {
        failKubernetesCalls(new KubernetesClientException("private Kubernetes failure",
                new IOException("transport failed", new ConnectException("connection refused"))));

        assertEquals(503, invoke(operation, "test-token").getStatusCode().value());
    }

    @ParameterizedTest
    @EnumSource(value = Operation.class, names = "SERVICES", mode = EnumSource.Mode.EXCLUDE)
    void timeoutReturnsServiceUnavailableTest(Operation operation) {
        failKubernetesCalls(new KubernetesClientException("private Kubernetes failure", new SocketTimeoutException()));

        assertEquals(503, invoke(operation, "test-token").getStatusCode().value());
    }

    @ParameterizedTest
    @EnumSource(value = Operation.class, names = "SERVICES", mode = EnumSource.Mode.EXCLUDE)
    void unknownClientFailureReturnsInternalServerErrorTest(Operation operation) {
        failKubernetesCalls(new KubernetesClientException("private Kubernetes failure"));

        assertEquals(500, invoke(operation, "test-token").getStatusCode().value());
    }

    @ParameterizedTest
    @EnumSource(value = Operation.class, names = "SERVICES", mode = EnumSource.Mode.EXCLUDE)
    void certificateFailureRemainsInternalServerErrorTest(Operation operation) {
        failKubernetesCalls(new KubernetesClientException("private Kubernetes failure", new SSLHandshakeException("bad certificate")));

        assertEquals(500, invoke(operation, "test-token").getStatusCode().value());
    }

    @ParameterizedTest
    @EnumSource(value = Operation.class, names = "SERVICES", mode = EnumSource.Mode.EXCLUDE)
    void unexpectedFailureReturnsInternalServerErrorTest(Operation operation) {
        failKubernetesCalls(new IllegalStateException("private configuration failure"));

        ResponseEntity<?> response = invoke(operation, "test-token");

        assertEquals(500, response.getStatusCode().value());
        assertFalse(String.valueOf(response.getBody()).contains("private configuration failure"));
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void invalidTokenIsRejectedBeforeKubernetesCallTest(Operation operation) {
        assertEquals(401, invoke(operation, "incorrect-token").getStatusCode().value());
        verifyNoInteractions(kubernetesClient);
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void missingTokenIsRejectedBeforeKubernetesCallTest(Operation operation) {
        assertEquals(401, invoke(operation, null).getStatusCode().value());
        verifyNoInteractions(kubernetesClient);
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void missingConfiguredTokenReturnsInternalServerErrorTest(Operation operation) {
        ReflectionTestUtils.setField(kubernetesService, "cicdToken", "");

        assertEquals(500, invoke(operation, "test-token").getStatusCode().value());
        verifyNoInteractions(kubernetesClient);
    }

    @Test
    void missingRequestAndServiceNameReturnBadRequestTest() {
        assertAll(
                () -> assertEquals(400, kubernetesService.scaleService("test-token", null).getStatusCode().value()),
                () -> assertEquals(400, kubernetesService.restartService("test-token", null).getStatusCode().value()),
                () -> assertEquals(400, kubernetesService.undeployService("test-token", null).getStatusCode().value()),
                () -> assertEquals(400, kubernetesService.rollbackService("test-token", null).getStatusCode().value()),
                () -> assertEquals(400, kubernetesService.configureAutoscaling("test-token", null).getStatusCode().value()),
                () -> assertEquals(400, kubernetesService.configureExposure("test-token", null).getStatusCode().value()),
                () -> assertEquals(400, kubernetesService.deployService("test-token", null, "authservice:local", null).getStatusCode().value()),
                () -> assertEquals(400, kubernetesService.restartService("test-token", new KubernetesServiceRequest()).getStatusCode().value())
        );
        verifyNoInteractions(kubernetesClient);
    }

    @Test
    void missingImageReturnsBadRequestTest() {
        assertEquals(400, kubernetesService.deployService("test-token", "authservice", null, null).getStatusCode().value());
        verifyNoInteractions(kubernetesClient);
    }

    @Test
    void missingReplicasReturnBadRequestWithoutScalingTest() throws Exception {
        KubernetesScaleRequest request = new ObjectMapper().readValue("{\"serviceName\":\"authservice\"}", KubernetesScaleRequest.class);

        ResponseEntity<?> response = kubernetesService.scaleService("test-token", request);

        assertEquals(400, response.getStatusCode().value());
        assertEquals("Replica count is required", response.getBody());
        verifyNoInteractions(kubernetesClient);
    }

    @Test
    void negativeReplicasReturnBadRequestWithoutScalingTest() {
        scaleRequest.setReplicas(-1);

        assertEquals(400, kubernetesService.scaleService("test-token", scaleRequest).getStatusCode().value());
        verifyNoInteractions(kubernetesClient);
    }

    @Test
    void explicitZeroReplicasAreAcceptedTest() throws Exception {
        Deployment deployment = deployment();
        when(kubernetesClient.apps().deployments().inNamespace("msinit").withName("auth-service").get()).thenReturn(deployment);
        KubernetesScaleRequest request = new ObjectMapper().readValue("{\"serviceName\":\"authservice\",\"replicas\":0}", KubernetesScaleRequest.class);

        assertEquals(202, kubernetesService.scaleService("test-token", request).getStatusCode().value());
        assertEquals(0, deployment.getSpec().getReplicas());
        verify(kubernetesClient.apps().deployments().inNamespace("msinit").resource(deployment)).update();
    }

    @ParameterizedTest
    @EnumSource(value = Operation.class, names = {"SCALE", "RESTART", "ROLLBACK", "AUTOSCALING"})
    void missingDeploymentReturnsNotFoundTest(Operation operation) {
        when(kubernetesClient.apps().deployments().inNamespace("msinit").withName("auth-service").get()).thenReturn(null);

        ResponseEntity<?> response = invoke(operation, "test-token");

        assertEquals(404, response.getStatusCode().value());
        assertEquals("Service is not deployed", response.getBody());
    }

    @Test
    void missingServiceExposureReturnsNotFoundTest() {
        when(kubernetesClient.services().inNamespace("msinit").withName("auth-service").get()).thenReturn(null);

        assertEquals(404, kubernetesService.configureExposure("test-token", exposureRequest).getStatusCode().value());
    }

    @Test
    void missingDeploymentStatusStillReturnsDeployedFalseTest() {
        when(kubernetesClient.apps().deployments().inNamespace("msinit").withName("auth-service").get()).thenReturn(null);

        ResponseEntity<?> response = kubernetesService.getServiceStatus("test-token", "authservice");

        assertEquals(200, response.getStatusCode().value());
        assertEquals(Map.of("serviceName", "authservice", "deployed", false), response.getBody());
    }

    @Test
    void undeployRemainsIdempotentTest() {
        assertEquals(202, kubernetesService.undeployService("test-token", serviceRequest).getStatusCode().value());
        assertEquals(202, kubernetesService.undeployService("test-token", serviceRequest).getStatusCode().value());
        verify(kubernetesClient.services().inNamespace("msinit").withName("auth-service"), times(2)).delete();
    }

    @ParameterizedTest
    @EnumSource(value = Operation.class, names = {"SCALE", "AUTOSCALING"})
    void disabledScalingStillReturnsBadRequestTest(Operation operation) {
        Deployment deployment = deployment();
        deployment.getMetadata().setAnnotations(Map.of("msinit.io/scaling", "disabled"));
        when(kubernetesClient.apps().deployments().inNamespace("msinit").withName("auth-service").get()).thenReturn(deployment);

        assertEquals(400, invoke(operation, "test-token").getStatusCode().value());
        assertEquals(1, deployment.getSpec().getReplicas());
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 503})
    void manifestApplicationPreservesKubernetesStatusTest(int status) throws Exception {
        Path manifest = MANIFEST_DIRECTORY.resolve("auth-service.yaml");
        files.when(() -> Files.list(MANIFEST_DIRECTORY)).thenAnswer(invocation -> Stream.of(manifest));
        files.when(() -> Files.readString(manifest)).thenReturn("kind: Deployment");
        doThrow(new KubernetesClientException("private Kubernetes failure", status, null))
                .when(kubernetesClient).load(any(InputStream.class));

        assertEquals(status, kubernetesService.deployService("test-token", "authservice", "authservice:local", null).getStatusCode().value());
    }

    @Test
    void unreadableManifestRemainsInternalServerErrorTest() throws Exception {
        Path manifest = MANIFEST_DIRECTORY.resolve("auth-service.yaml");
        files.when(() -> Files.list(MANIFEST_DIRECTORY)).thenAnswer(invocation -> Stream.of(manifest));
        files.when(() -> Files.readString(manifest)).thenThrow(new IOException("private file failure"));

        assertEquals(500, kubernetesService.deployService("test-token", "authservice", "authservice:local", null).getStatusCode().value());
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 503})
    void publicIngressApplicationPreservesKubernetesStatusTest(int status) throws Exception {
        exposureRequest.setMode("public");
        exposureRequest.setHost("auth.example.com");
        exposureRequest.setTlsSecretName("auth-tls");
        environment.setProperty("authservice.ingress.mode", "public");
        environment.setProperty("authservice.ingress.host", "auth.example.com");
        environment.setProperty("authservice.ingress.tls.secret.name", "auth-tls");
        when(kubernetesClient.configMaps().inNamespace("msinit").withName("service-exposure").get()).thenReturn(null);
        when(kubernetesClient.services().inNamespace("msinit").withName("auth-service").get())
                .thenReturn(new ServiceBuilder().withNewSpec().addNewPort().withPort(6001).endPort().endSpec().build());
        files.when(() -> Files.readString(MANIFEST_DIRECTORY.resolve("public-ingress.yaml"))).thenReturn("kind: Ingress");
        doThrow(new KubernetesClientException("private Kubernetes failure", status, null))
                .when(kubernetesClient).load(any(InputStream.class));

        assertEquals(status, kubernetesService.configureExposure("test-token", exposureRequest).getStatusCode().value());
    }

    private Deployment deployment() {
        return new DeploymentBuilder().withNewMetadata().withName("auth-service").endMetadata()
                .withNewSpec().withReplicas(1).endSpec().build();
    }

    @SuppressWarnings("unchecked")
    private <T, L, R extends Resource<T>> void mockNamespace(MixedOperation<T, L, R> operation, Class<?> resourceType) {
        NonNamespaceOperation<T, L, R> namespacedOperation = mock(NonNamespaceOperation.class, RETURNS_DEEP_STUBS);
        R resource = (R) mock(resourceType, RETURNS_DEEP_STUBS);
        when(operation.inNamespace("msinit")).thenReturn(namespacedOperation);
        when(namespacedOperation.withName(anyString())).thenReturn(resource);
        when(namespacedOperation.resource(any())).thenReturn(resource);
        when(resource.get()).thenReturn(null);
    }

    private void failKubernetesCalls(RuntimeException exception) {
        doThrow(exception).when(kubernetesClient).secrets();
        doThrow(exception).when(kubernetesClient).apps();
        doThrow(exception).when(kubernetesClient).autoscaling();
        doThrow(exception).when(kubernetesClient).services();
    }

    private ResponseEntity<?> invoke(Operation operation, String token) {
        return switch(operation) {
            case DEPLOY -> kubernetesService.deployService(token, "authservice", "authservice:local", null);
            case SCALE -> kubernetesService.scaleService(token, scaleRequest);
            case RESTART -> kubernetesService.restartService(token, serviceRequest);
            case STATUS -> kubernetesService.getServiceStatus(token, "authservice");
            case SERVICES -> kubernetesService.getServices(token);
            case UNDEPLOY -> kubernetesService.undeployService(token, serviceRequest);
            case ROLLBACK -> kubernetesService.rollbackService(token, serviceRequest);
            case AUTOSCALING -> kubernetesService.configureAutoscaling(token, autoscalingRequest);
            case EXPOSURE -> kubernetesService.configureExposure(token, exposureRequest);
        };
    }
}
