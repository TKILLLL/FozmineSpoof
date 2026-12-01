package org.phantam.fozminespoofcore.chat.ai;

import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.chat.TranslatorService;
import org.phantam.fozminespoofcore.config.ChatConfig;
import org.phantam.fozminespoofcore.config.ConfigManager;

import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Dual-mode ("auto" + fixed ISO) language resolution, culturally matched slang directives,
 * and output language verification/translation backed by {@link ChatConfig} and {@link TranslatorService}.
 */
public class AiLanguageService {

    public enum ResolutionConfidence {
        FIXED,
        EXPLICIT_SWITCH,
        HIGH_INCOMING,
        CONTEXT_FALLBACK,
        DEFAULT_FALLBACK
    }

    public record LanguageResolution(String language, ResolutionConfidence confidence) {
        public LanguageResolution {
            language = normalizeLangCode(language);
            confidence = (confidence != null) ? confidence : ResolutionConfidence.DEFAULT_FALLBACK;
        }

        public boolean shouldForceTranslate() {
            return confidence == ResolutionConfidence.FIXED
                    || confidence == ResolutionConfidence.EXPLICIT_SWITCH
                    || confidence == ResolutionConfidence.HIGH_INCOMING;
        }
    }

    private static final String DEFAULT_LANG = "en";

    private final Supplier<ChatConfig> chatConfigSupplier;
    private final TranslatorService translatorService;
    private final Logger logger;

    public AiLanguageService(ConfigManager configManager, TranslatorService translatorService, Logger logger) {
        this(configManager != null ? configManager::getChatConfig : () -> null, translatorService, logger);
    }

    public AiLanguageService(ChatConfig chatConfig, TranslatorService translatorService, Logger logger) {
        this(() -> chatConfig, translatorService, logger);
    }

    public AiLanguageService(Supplier<ChatConfig> chatConfigSupplier,
                             TranslatorService translatorService,
                             Logger logger) {
        this.chatConfigSupplier = (chatConfigSupplier != null) ? chatConfigSupplier : () -> null;
        this.translatorService = (translatorService != null) ? translatorService : new TranslatorService();
        this.logger = (logger != null) ? logger : Logger.getLogger(AiLanguageService.class.getName());
    }

    /**
     * Resolves the target ISO language code for a reply based on {@link ChatConfig#getTranslationTarget()}:
     * <ul>
     *   <li>Fixed ISO code (e.g. {@code "vi"}, {@code "en"}, {@code "es"}): always returns that fixed ISO code.</li>
     *   <li>{@code "auto"} or {@code "none"}: checks explicit language switch requests, then infers from
     *       {@code incomingMessage}, then {@code recentContextLanguage}, then {@link ChatConfig#getFallbackLanguage()}
     *       (default {@code "en"}).</li>
     * </ul>
     */
    public String resolveTargetLanguage(String incomingMessage, String recentContextLanguage) {
        return resolveTargetLanguageDetailed(incomingMessage, recentContextLanguage).language();
    }

    /**
     * Resolves the target ISO language code together with its {@link ResolutionConfidence}.
     */
    public LanguageResolution resolveTargetLanguageDetailed(String incomingMessage, String recentContextLanguage) {
        ChatConfig chatConfig = chatConfigSupplier.get();
        String fallback = resolveFallbackLanguage(chatConfig);

        if (chatConfig != null && !chatConfig.isTranslationAutoMode() && !chatConfig.isTranslationDisabled()) {
            String fixed = normalizeLangCode(chatConfig.getTranslationTarget());
            if (!fixed.isEmpty()) {
                AiDebugTracer.trace(AiDebugTracer.Category.LANG, logger,
                        "Resolved fixed targetLang=%s", fixed);
                return new LanguageResolution(fixed, ResolutionConfidence.FIXED);
            }
        }

        String explicitSwitch = ServerContextTracker.detectExplicitLanguageSwitch(incomingMessage);
        if (!explicitSwitch.isEmpty()) {
            AiDebugTracer.trace(AiDebugTracer.Category.LANG, logger,
                    "Resolved auto targetLang=%s from explicit language switch", explicitSwitch);
            return new LanguageResolution(explicitSwitch, ResolutionConfidence.EXPLICIT_SWITCH);
        }

        String detected = ServerContextTracker.inferLanguage(incomingMessage);
        if (!detected.isEmpty()) {
            AiDebugTracer.trace(AiDebugTracer.Category.LANG, logger,
                    "Resolved auto targetLang=%s from incoming message", detected);
            return new LanguageResolution(detected, ResolutionConfidence.HIGH_INCOMING);
        }

        String recent = normalizeLangCode(recentContextLanguage);
        if (!recent.isEmpty() && !"auto".equals(recent) && !"none".equals(recent)) {
            AiDebugTracer.trace(AiDebugTracer.Category.LANG, logger,
                    "Resolved auto targetLang=%s from recent context", recent);
            return new LanguageResolution(recent, ResolutionConfidence.CONTEXT_FALLBACK);
        }

        AiDebugTracer.trace(AiDebugTracer.Category.LANG, logger,
                "Resolved fallback targetLang=%s", fallback);
        return new LanguageResolution(fallback, ResolutionConfidence.DEFAULT_FALLBACK);
    }

    /**
     * Returns a prompt directive instructing the LLM which language to write in.
     */
    public String getLanguageDirective(String langCode) {
        String code = normalizeLangCode(langCode);
        if (code.isEmpty()) {
            code = DEFAULT_LANG;
        }
        return switch (code) {
            case "vi" -> "Reply strictly in natural Vietnamese (casual gamer Vietnamese; never switch to English sentences).";
            case "en" -> "Reply strictly in natural English (casual gamer English).";
            case "es" -> "Reply strictly in natural Spanish (casual gamer Spanish).";
            case "zh" -> "Reply strictly in natural Simplified Chinese (casual gamer Chinese).";
            case "de" -> "Reply strictly in natural German (casual gamer German).";
            default -> "Reply strictly in language '" + code + "'.";
        };
    }

    /**
     * Returns culturally matched casual gamer slang hints for {@code langCode}.
     * Never injects English catchphrases into non-English target languages.
     */
    public String getSlangHint(String langCode) {
        return defaultSlangHint(langCode);
    }

    public static String defaultSlangHint(String langCode) {
        String code = normalizeLangCode(langCode);
        if (code.isEmpty()) {
            code = DEFAULT_LANG;
        }
        return switch (code) {
            case "vi" -> "Use natural Vietnamese gamer slang and casual particles (e.g., nha, nhe, bro, farm, cave, khoang, ae, vcl) without English catchphrases like ngl or smh.";
            case "en" -> "Use casual English gamer slang (e.g., lol, bro, dia, obby, brb, ngl, smh).";
            case "es" -> "Use casual Spanish gamer slang (e.g., jajaja, bro, mina, xfa, gg).";
            case "zh" -> "Use casual simplified Chinese gamer terms (e.g., 666, 刷怪, 挖矿, 兄弟).";
            case "de" -> "Use casual German gamer slang (e.g., lol, digga, erz, nh).";
            default -> "Use casual gamer phrasing natural to language '" + code + "' without mixing English catchphrases.";
        };
    }

    /**
     * Confidence-aware output language verification. Skips back-translation when {@code resolution}
     * is an auto-fallback ({@link ResolutionConfidence#CONTEXT_FALLBACK} or {@link ResolutionConfidence#DEFAULT_FALLBACK}),
     * trusting the LLM's own language detection/output.
     */
    public String ensureTargetLanguage(String reply, LanguageResolution resolution) {
        if (reply == null || reply.isBlank()) {
            return "";
        }
        if (resolution == null) {
            return reply;
        }
        if (!resolution.shouldForceTranslate()) {
            ChatConfig chatConfig = chatConfigSupplier.get();
            if (chatConfig != null && chatConfig.isTranslationDisabled()) {
                return reply;
            }
            String hintLang = normalizeLangCode(resolution.language());
            String inferredReply = ServerContextTracker.inferLanguage(reply);
            if (!inferredReply.isEmpty() && !Objects.equals(inferredReply, hintLang)) {
                AiDebugTracer.trace(AiDebugTracer.Category.LANG, logger,
                        "Skipped back-translation in auto-fallback mode (confidence=%s, inferredReply=%s, hintLang=%s)",
                        resolution.confidence(), inferredReply, hintLang);
            }
            return reply;
        }
        return ensureTargetLanguage(reply, resolution.language());
    }

    /**
     * Verifies that {@code reply} matches {@code targetLang}; if a confident language mismatch is detected
     * and translation is enabled, translates {@code reply} into {@code targetLang} via {@link TranslatorService}.
     */
    public String ensureTargetLanguage(String reply, String targetLang) {
        if (reply == null || reply.isBlank()) {
            return "";
        }
        String normalizedTarget = normalizeLangCode(targetLang);
        if (normalizedTarget.isEmpty() || "auto".equals(normalizedTarget) || "none".equals(normalizedTarget)) {
            return reply;
        }

        ChatConfig chatConfig = chatConfigSupplier.get();
        if (chatConfig != null && chatConfig.isTranslationDisabled()) {
            return reply;
        }

        String provider = (chatConfig != null && chatConfig.getTranslationProvider() != null)
                ? chatConfig.getTranslationProvider().trim() : "google";
        if ("none".equalsIgnoreCase(provider)) {
            return reply;
        }

        String detected = ServerContextTracker.inferLanguage(reply);
        if (detected.isEmpty() || Objects.equals(detected, normalizedTarget)) {
            return reply;
        }

        String apiKey = (chatConfig != null) ? chatConfig.getTranslationApiKey() : "";
        String translated = translatorService.translate(reply, normalizedTarget, provider, apiKey);
        if (translated != null && !translated.isBlank()) {
            AiDebugTracer.trace(AiDebugTracer.Category.LANG, logger,
                    "Translated mismatched output (%s -> %s) via %s: '%s' -> '%s'",
                    detected, normalizedTarget, provider,
                    AiDebugTracer.truncate(reply, 60), AiDebugTracer.truncate(translated, 60));
            return translated;
        }

        AiDebugTracer.trace(AiDebugTracer.Category.LANG, logger,
                "Translation fallback kept original output (detected=%s, target=%s, provider=%s)",
                detected, normalizedTarget, provider);
        return reply;
    }

    private static String resolveFallbackLanguage(ChatConfig chatConfig) {
        if (chatConfig != null) {
            String fb = normalizeLangCode(chatConfig.getFallbackLanguage());
            if (!fb.isEmpty() && !"auto".equals(fb) && !"none".equals(fb)) {
                return fb;
            }
        }
        return DEFAULT_LANG;
    }

    private static String normalizeLangCode(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }
}
