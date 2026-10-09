package com.example.demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBot;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import io.github.dev_abdulhay.telegramauth.miniapp.TelegramMiniAppProperties;
import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.http.HttpClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Spec §7 step 1: {@code POST /session} advertises a Mini App link when configured. */
class MiniAppLinkOnCreateSessionTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** Exposes the protected hook so the defensive path can be pinned. */
    static class ProbeController extends DemoAuthController {
        ProbeController(DemoSessionService s, TelegramBotModule m) { super(s, m); }
        String linkFor(String raw) { return miniAppLink(raw); }
    }

    private static TelegramBotModule module() {
        return TelegramBotModule.builder("123:ABC", "demo_bot")
                .bot(new TelegramBot(HttpClient.newHttpClient(), "123:ABC") {
                    @Override public void sendMessage(long chatId, String text) { }
                })
                .build();
    }

    private static JsonNode create(TelegramMiniAppProperties props) throws Exception {
        TelegramBotModule m = module();
        DemoAuthController c = new DemoAuthController(
                new DemoSessionService(new StubSessionRepo(), new TokenGenerator(), m), m);
        if (props != null) c.setTelegramMiniAppProperties(props);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(c).build();
        return JSON.readTree(mvc.perform(post("/api/demo-auth/session")).andReturn().getResponse().getContentAsString());
    }

    @Test
    void enabledWithAnAppNameAddsTheLink() throws Exception {
        TelegramMiniAppProperties p = new TelegramMiniAppProperties();
        p.setEnabled(true);
        p.setAppName("store");
        JsonNode body = create(p);
        assertThat(body.get("miniAppLink").asText())
                .isEqualTo("https://t.me/demo_bot/store?startapp=" + body.get("token").asText());
    }

    @Test
    void noPropertiesDisabledOrNoAppNameLeavesTheFieldOut() throws Exception {
        assertThat(create(null).has("miniAppLink")).isFalse();
        TelegramMiniAppProperties disabled = new TelegramMiniAppProperties();
        disabled.setAppName("store");
        assertThat(create(disabled).has("miniAppLink")).isFalse();
        TelegramMiniAppProperties noName = new TelegramMiniAppProperties();
        noName.setEnabled(true);
        assertThat(create(noName).has("miniAppLink")).isFalse();
    }

    @Test
    void aTokenOutsideTheStartAppAlphabetYieldsNoLinkInsteadOfAnError() {
        TelegramBotModule m = module();
        ProbeController c = new ProbeController(
                new DemoSessionService(new StubSessionRepo(), new TokenGenerator(), m), m);
        TelegramMiniAppProperties p = new TelegramMiniAppProperties();
        p.setEnabled(true);
        p.setAppName("store");
        c.setTelegramMiniAppProperties(p);
        assertThat(c.linkFor("not=valid")).isNull();
    }
}
