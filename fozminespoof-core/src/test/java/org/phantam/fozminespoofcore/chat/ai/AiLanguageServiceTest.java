package org.phantam.fozminespoofcore.chat.ai;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofcore.chat.TranslatorService;
import org.phantam.fozminespoofcore.config.ChatConfig;

import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiLanguageServiceTest {

    private Logger newSilentLogger() {
        Logger logger = Logger.getLogger("AiLanguageServiceTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        return logger;
    }

    @Test
    @DisplayName("Auto mode resolves incoming -> recent context -> fallback language; fixed mode forces translation-target")
    void testDualAutoAndFixedResolution() {
        YamlConfiguration autoYaml = new YamlConfiguration();
        autoYaml.set("chat-system.translation-target", "auto");
        autoYaml.set("chat-system.fallback-language", "en");
        ChatConfig autoConfig = new ChatConfig(autoYaml);

        TranslatorService translator = mock(TranslatorService.class);
        AiLanguageService autoService = new AiLanguageService(autoConfig, translator, newSilentLogger());

        assertEquals("vi", autoService.resolveTargetLanguage("mn dang dao khoang o dau v", "en"));
        assertEquals("en", autoService.resolveTargetLanguage("anyone want to mine diamonds", "vi"));
        assertEquals("vi", autoService.resolveTargetLanguage("haha", "vi"));
        assertEquals("en", autoService.resolveTargetLanguage("gg", ""));

        YamlConfiguration fixedYaml = new YamlConfiguration();
        fixedYaml.set("chat-system.translation-target", "vi");
        fixedYaml.set("chat-system.fallback-language", "en");
        ChatConfig fixedConfig = new ChatConfig(fixedYaml);
        AiLanguageService fixedService = new AiLanguageService(fixedConfig, translator, newSilentLogger());

        assertEquals("vi", fixedService.resolveTargetLanguage("hello everyone how are you", "en"));
    }

    @Test
    @DisplayName("Slang hints are culturally matched and never leak English catchphrases into non-English targets")
    void testCulturallyMatchedSlangHintsAndDirectives() {
        AiLanguageService service = new AiLanguageService((ChatConfig) null, mock(TranslatorService.class), newSilentLogger());

        String viHint = service.getSlangHint("vi");
        assertTrue(viHint.contains("Vietnamese"));
        assertFalse(viHint.contains("Use casual English gamer slang"));

        String esHint = service.getSlangHint("es");
        assertTrue(esHint.contains("Spanish"));

        String enHint = service.getSlangHint("en");
        assertTrue(enHint.contains("English"));

        assertTrue(service.getLanguageDirective("vi").contains("Vietnamese"));
        assertTrue(service.getLanguageDirective("en").contains("English"));
    }

    @Test
    @DisplayName("ensureTargetLanguage translates mismatched outputs via TranslatorService and skips neutral/matching or disabled")
    void testEnsureTargetLanguage() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("chat-system.translation-target", "auto");
        yaml.set("chat-system.fallback-language", "en");
        yaml.set("chat-system.translation-provider", "google");
        ChatConfig chatConfig = new ChatConfig(yaml);

        TranslatorService translator = mock(TranslatorService.class);
        when(translator.translate(anyString(), eq("vi"), eq("google"), eq("")))
                .thenReturn("toi dang di dao kim cuong ne");

        AiLanguageService service = new AiLanguageService(chatConfig, translator, newSilentLogger());

        // Mismatched English output for targetLang="vi" -> translated
        String corrected = service.ensureTargetLanguage("anyone want to go mining today", "vi");
        assertEquals("toi dang di dao kim cuong ne", corrected);
        verify(translator, times(1)).translate(anyString(), eq("vi"), eq("google"), eq(""));

        // Matching Vietnamese output -> no translation call
        String matched = service.ensureTargetLanguage("toi dang o spawn ne nha", "vi");
        assertEquals("toi dang o spawn ne nha", matched);
        verifyNoMoreInteractions(translator);

        // Neutral short token -> no translation call
        assertEquals("gg", service.ensureTargetLanguage("gg", "vi"));
        verifyNoMoreInteractions(translator);

        // Disabled ("none") -> no translation call
        YamlConfiguration noneYaml = new YamlConfiguration();
        noneYaml.set("chat-system.translation-target", "none");
        AiLanguageService disabledService = new AiLanguageService(new ChatConfig(noneYaml), translator, newSilentLogger());
        assertEquals("anyone want to mine", disabledService.ensureTargetLanguage("anyone want to mine", "vi"));
        verifyNoMoreInteractions(translator);
    }
}
