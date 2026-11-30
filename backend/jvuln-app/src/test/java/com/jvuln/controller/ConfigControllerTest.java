package com.jvuln.controller;

import com.jvuln.llm.LlmEndpoint;
import com.jvuln.llm.LlmRequest;
import com.jvuln.llm.LlmResponse;
import com.jvuln.llm.PromptRegistry;
import com.jvuln.llm.impl.LlmConfigProvider;
import com.jvuln.llm.impl.OpenAiCompatClient;
import com.jvuln.store.JavaProfileRepository;
import com.jvuln.store.LlmConfigRepository;
import com.jvuln.store.PocExpCredentialsRepository;
import com.jvuln.store.PocExpCredentialsService;
import com.jvuln.store.ProxySettingsService;
import com.jvuln.store.entity.LlmConfig;
import com.jvuln.store.entity.ProxySettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ConfigControllerTest {

    private final LlmConfigRepository repository = mock(LlmConfigRepository.class);
    private final JavaProfileRepository javaProfiles = mock(JavaProfileRepository.class);
    private final PromptRegistry prompts = mock(PromptRegistry.class);
    private final OpenAiCompatClient client = mock(OpenAiCompatClient.class);
    private final ProxySettingsService proxySettings = mock(ProxySettingsService.class);
    private final PocExpCredentialsService pocExpCredentials = mock(PocExpCredentialsService.class);
    private ConfigController controller;

    @BeforeEach
    void setUp() {
        controller = new ConfigController(repository, javaProfiles, prompts, client,
                proxySettings, pocExpCredentials);
    }

    @Test
    void createPreservesEndpoint() {
        LlmConfig incoming = config(LlmEndpoint.RESPONSES.getPath());

        ResponseEntity<LlmConfig> response = controller.create(incoming);

        assertEquals(LlmEndpoint.RESPONSES.getPath(), response.getBody().getEndpoint());
        ArgumentCaptor<LlmConfig> saved = ArgumentCaptor.forClass(LlmConfig.class);
        verify(repository).save(saved.capture());
        assertEquals(LlmEndpoint.RESPONSES.getPath(), saved.getValue().getEndpoint());
    }

    @Test
    void createRejectsUnknownEndpoint() {
        assertThrows(IllegalArgumentException.class,
                () -> controller.create(config("/v1/unknown")));
        verify(repository, never()).save(any(LlmConfig.class));
    }

    @Test
    void connectionTestUsesConfiguredEndpointThroughUnifiedClient() {
        LlmConfig config = config(LlmEndpoint.MESSAGES.getPath());
        when(repository.findById(7L)).thenReturn(Optional.of(config));
        when(prompts.getPrompt("current/config-connection-test")).thenReturn("connection task");
        when(client.chat(any(LlmConfigProvider.ActiveConfig.class), any(LlmRequest.class)))
                .thenReturn(new LlmResponse("PONG", 2, 1, "result-model", "stop"));

        ResponseEntity<Map<String, Object>> response = controller.test(7L);

        assertEquals(Boolean.TRUE, response.getBody().get("ok"));
        ArgumentCaptor<LlmConfigProvider.ActiveConfig> active =
                ArgumentCaptor.forClass(LlmConfigProvider.ActiveConfig.class);
        verify(client).chat(active.capture(), any(LlmRequest.class));
        assertEquals(LlmEndpoint.MESSAGES.getPath(), active.getValue().getEndpoint());
    }

    @Test
    void activateRejectsUnknownEndpointBeforeChangingActiveConfig() {
        when(repository.findById(7L)).thenReturn(Optional.of(config("/v1/unknown")));

        assertThrows(IllegalArgumentException.class, () -> controller.activate(7L));

        verify(repository, never()).deactivateAll();
        verify(repository, never()).save(any(LlmConfig.class));
    }

    @Test
    void connectionTestRejectsUnknownEndpointBeforeCallingClient() {
        when(repository.findById(7L)).thenReturn(Optional.of(config("/v1/unknown")));

        ResponseEntity<Map<String, Object>> response = controller.test(7L);

        assertEquals(Boolean.FALSE, response.getBody().get("ok"));
        assertTrue(response.getBody().get("error").toString().contains("endpoint"));
        verify(client, never()).chat(any(LlmConfigProvider.ActiveConfig.class), any(LlmRequest.class));
    }

    @Test
    void validatesTheRetryBudgetAndServesItToTheBrowser() throws Exception {
        ProxySettings saved = new ProxySettings();
        saved.setHttpMaxRetries(2);
        saved.setLlmMaxRetries(7);
        when(proxySettings.getSettings()).thenReturn(saved);
        when(proxySettings.updateSettings(any())).thenAnswer(invocation -> invocation.getArgument(0));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller, new HttpPolicyController(proxySettings, 45000))
                .build();

        mvc.perform(get("/api/http-policy"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.timeoutMs").value(45000))
                .andExpect(jsonPath("$.maxRetries").value(2));
        mvc.perform(put("/api/config/proxy").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"httpMaxRetries\":-1}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/config/proxy").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"llmMaxRetries\":11}"))
                .andExpect(status().isBadRequest());
        verify(proxySettings, never()).updateSettings(any());
        mvc.perform(put("/api/config/proxy").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"httpMaxRetries\":0,\"llmMaxRetries\":2}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.httpMaxRetries").value(0))
                .andExpect(jsonPath("$.llmMaxRetries").value(2));
    }

    @Test
    void validatesAndSavesAnIndependentLlmProxy() throws Exception {
        when(proxySettings.updateSettings(any())).thenAnswer(invocation -> invocation.getArgument(0));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();
        String config = "{\"proxyType\":\"NONE\",\"llmProxyType\":\"HTTP\",\"llmProxyHost\":\"127.0.0.1\","
                + "\"llmProxyPort\":8081,\"llmConnectTimeout\":9000,\"llmTimeout\":120000}";

        mvc.perform(post("/api/config/proxy/test").contentType(MediaType.APPLICATION_JSON).content(config))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        verify(proxySettings, never()).updateSettings(any());
        mvc.perform(put("/api/config/proxy").contentType(MediaType.APPLICATION_JSON)
                        .content(config.replace("8081", "65536")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());
        mvc.perform(put("/api/config/proxy").contentType(MediaType.APPLICATION_JSON).content(config))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.llmProxyPort").value(8081))
                .andExpect(jsonPath("$.llmConnectTimeout").value(9000));
    }

    @Test
    void credentialsEndpointBindsUpdateAndOnlyReturnsStatus() throws Exception {
        PocExpCredentialsRepository credentialsRepository = mock(PocExpCredentialsRepository.class);
        when(credentialsRepository.findById(1L)).thenReturn(Optional.empty());
        PocExpCredentialsService service = new PocExpCredentialsService(credentialsRepository, "", "");
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new ConfigController(
                repository, javaProfiles, prompts, client, proxySettings, service)).build();

        mvc.perform(get("/api/config/poc-exp-credentials"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tavilyConfigured").value(false))
                .andExpect(jsonPath("$.tavilyApiKey").doesNotExist());
        mvc.perform(put("/api/config/poc-exp-credentials")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tavilyApiKey\":\"tavily-secret\",\"mineruApiToken\":\"mineru-secret\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tavilySource").value("database"))
                .andExpect(jsonPath("$.mineruConfigured").value(true))
                .andExpect(jsonPath("$.tavilyApiKey").doesNotExist())
                .andExpect(jsonPath("$.mineruApiToken").doesNotExist());

        ArgumentCaptor<com.jvuln.store.entity.PocExpCredentials> saved =
                ArgumentCaptor.forClass(com.jvuln.store.entity.PocExpCredentials.class);
        verify(credentialsRepository).save(saved.capture());
        assertEquals("tavily-secret", saved.getValue().getTavilyApiKey());
        assertEquals("mineru-secret", saved.getValue().getMineruApiToken());
    }

    private LlmConfig config(String endpoint) {
        LlmConfig config = new LlmConfig();
        config.setName("test");
        config.setBaseUrl("https://example.test/v1");
        config.setApiKey("secret");
        config.setModel("model");
        config.setEndpoint(endpoint);
        return config;
    }
}
