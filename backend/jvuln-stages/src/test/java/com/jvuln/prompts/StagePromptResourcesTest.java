package com.jvuln.prompts;

import com.jvuln.llm.LlmPromptStage;
import com.jvuln.llm.PromptContext;
import com.jvuln.llm.PromptManager;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.util.StreamUtils;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StagePromptResourcesTest {

    @Test
    void everyPipelineStageHasAResolvablePromptLayer() {
        PromptManager manager = new PromptManager(new DefaultResourceLoader());

        for (LlmPromptStage stage : LlmPromptStage.values()) {
            PromptContext context = manager.resolve(stage);
            assertFalse(context.getGlobalPrompt().trim().isEmpty());
            assertFalse(context.getStagePrompt().trim().isEmpty());
        }
    }

    @Test
    void stageFourPromptsRequirePocExpReferences() throws Exception {
        DefaultResourceLoader loader = new DefaultResourceLoader();
        String system = StreamUtils.copyToString(loader.getResource(
                "classpath:prompts/current/artifact-agent-system.md").getInputStream(),
                StandardCharsets.UTF_8);
        String user = StreamUtils.copyToString(loader.getResource(
                "classpath:prompts/current/artifact-agent-user.md").getInputStream(),
                StandardCharsets.UTF_8);

        assertTrue(system.contains("primary reproduction references"));
        assertTrue(user.contains("{{poc_exp_findings}}"));
        assertTrue(user.contains("before writing files"));
    }
}
