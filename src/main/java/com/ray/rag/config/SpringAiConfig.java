package com.ray.rag.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.*;
import org.springframework.ai.openai.api.OpenAiApi;
import reactor.core.publisher.Flux;
import com.ray.rag.service.ModelProfiles;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SpringAiConfig {

    @Bean
    public ChatClient chatClient(ChatModel chatModel, ModelProfiles profiles) {
        return ChatClient.builder(new ChatModel() {
            private ChatModel local;
            private synchronized ChatModel choose() {
                if (!profiles.local()) return chatModel;
                if (local == null) {
                    var view = profiles.view("local");
                    if (!view.configured()) throw new IllegalStateException("本地模型配置无效");
                    var api = OpenAiApi.builder().baseUrl(profiles.url(true).replaceFirst("/v1$", ""))
                            .apiKey(profiles.key(true)).build();
                    local = OpenAiChatModel.builder().openAiApi(api)
                            .defaultOptions(OpenAiChatOptions.builder().model(view.chat()).build()).build();
                }
                return local;
            }
            public ChatResponse call(Prompt prompt) { return choose().call(prompt); }
            public Flux<ChatResponse> stream(Prompt prompt) { return choose().stream(prompt); }
        }).build();
    }
}