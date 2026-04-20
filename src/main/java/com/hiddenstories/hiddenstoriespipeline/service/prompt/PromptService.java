package com.hiddenstories.hiddenstoriespipeline.service.prompt;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Loads prompt templates from src/main/resources/prompts/
 * Uses simple {{varName}} substitution — no Thymeleaf, no parser conflicts.
 */
@Slf4j
@Service
public class PromptService {

    private static final String PROMPTS_PATH = "prompts/";

    public String render(String templateName, Map<String, Object> variables) {
        String template = loadTemplate(templateName);
        String rendered = substitute(template, variables);
        log.debug("Rendered prompt [{}] — {} chars", templateName, rendered.length());
        return rendered;
    }

    private String loadTemplate(String templateName) {
        String path = PROMPTS_PATH + templateName + ".md";
        try {
            ClassPathResource resource = new ClassPathResource(path);
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RuntimeException("Prompt template not found: " + path, e);
        }
    }

    private String substitute(String template, Map<String, Object> variables) {
        String result = template;
        for (Map.Entry<String, Object> entry : variables.entrySet()) {
            String placeholder = "{{" + entry.getKey() + "}}";
            String value = entry.getValue() == null ? "" : entry.getValue().toString();
            result = result.replace(placeholder, value);
        }
        return result;
    }
}