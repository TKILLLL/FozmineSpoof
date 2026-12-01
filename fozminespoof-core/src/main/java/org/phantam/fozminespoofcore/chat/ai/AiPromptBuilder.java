package org.phantam.fozminespoofcore.chat.ai;

import org.phantam.fozminespoofcore.config.AiConfig;

import java.util.List;

/**
 * Builds concise, low-latency, "0% AI slop" system and user prompts across all five chat AI modes:
 * {@code CHAT_PLAYER}, {@code CHAT_GENERAL}, {@code CHAT_BOT2BOT}, {@code CHAT_HELP}, and {@code CHAT_PM}.
 */
public class AiPromptBuilder {

    public static final int MAX_KB_CONTEXT_CHARS = 600;

    public static final String NATURAL_STYLE_DIRECTIVE =
            "Adapt your speaking style naturally to the conversation's language — "
            + "NEVER paste English catchphrases (like 'deadass', 'ngl', 'smh', 'oof') verbatim into non-English sentences, "
            + "and avoid writing entire replies in ALL CAPS.";

    public static final String PERSONA_BALANCE_DIRECTIVE =
            "Treat your personality vibe as subtle background temperament, NOT a script or catchphrase to repeat. "
            + "Prioritize answering what the player just said directly. Do NOT bring up your job/hobby (e.g. building, mining, farming) in every reply, especially if already mentioned in recent messages.";

    public static final String AUTO_LANGUAGE_FALLBACK_NOTE =
            "Match the player's actual language if clearly identifiable (including unaccented Vietnamese or local slang).";

    public static final String ZERO_AI_SLOP_RULES = """
            - ZERO robotic assistant greetings ("How can I help", "Sure!", "Certainly!", "Of course!").
            - ZERO Markdown (**bold**, *italic*, backticks), bullet lists, numbered lists, or em-dashes.
            - No repetitive toxic insults and never copy or echo what previous speakers just said.
            - Keep replies as short natural gamer bursts (3-14 words), plain single-line Minecraft chat.""";

    private final AiConfig aiConfig;
    private final AiPersonalityManager personalityManager;
    private final AiLanguageService languageService;

    public AiPromptBuilder(AiConfig aiConfig,
                           AiPersonalityManager personalityManager,
                           AiLanguageService languageService) {
        this.aiConfig = aiConfig;
        this.personalityManager = personalityManager;
        this.languageService = languageService;
    }

    /**
     * Builds the system prompt for {@code CHAT_PLAYER}, {@code CHAT_PM}, or {@code CHAT_HELP}.
     */
    public String buildPlayerToAiSystemPrompt(String botName, String senderName, String targetLang,
                                              String langHint, boolean isHelpMode, boolean isPrivateMsg,
                                              String liveServerContext, List<String> recentBotLines) {
        return buildPlayerToAiSystemPrompt(
                botName, senderName, targetLang, false, langHint,
                isHelpMode, isPrivateMsg, liveServerContext, recentBotLines);
    }

    /**
     * Confidence-aware overload for {@code CHAT_PLAYER}, {@code CHAT_PM}, or {@code CHAT_HELP}.
     */
    public String buildPlayerToAiSystemPrompt(String botName, String senderName,
                                              AiLanguageService.LanguageResolution resolution,
                                              String langHint, boolean isHelpMode, boolean isPrivateMsg,
                                              String liveServerContext, List<String> recentBotLines) {
        String targetLang = (resolution != null && !resolution.language().isBlank()) ? resolution.language() : "en";
        boolean isAutoFallback = (resolution != null && !resolution.shouldForceTranslate());
        return buildPlayerToAiSystemPrompt(
                botName, senderName, targetLang, isAutoFallback, langHint,
                isHelpMode, isPrivateMsg, liveServerContext, recentBotLines);
    }

    private String buildPlayerToAiSystemPrompt(String botName, String senderName, String targetLang,
                                               boolean isAutoFallback, String langHint, boolean isHelpMode,
                                               boolean isPrivateMsg, String liveServerContext,
                                               List<String> recentBotLines) {
        String safeBot = (botName != null) ? botName : "";
        String safeSender = (senderName != null) ? senderName : "";
        String safeTargetLang = (targetLang != null && !targetLang.isBlank()) ? targetLang : "en";
        String safeLangHint = resolveEffectiveSlangHint(safeTargetLang, langHint);
        String langDirective = resolveLanguageDirective(safeTargetLang);
        String liveContext = (liveServerContext != null) ? liveServerContext.trim() : "";

        if (isHelpMode) {
            return buildHelpSystemPrompt(safeBot, safeSender, safeTargetLang, safeLangHint,
                    langDirective, isAutoFallback, isPrivateMsg, liveContext);
        }

        AiPersonalityManager.BotProfile profile = (personalityManager != null)
                ? personalityManager.getProfile(safeBot)
                : null;
        String personality = (profile != null && profile.personality() != null) ? profile.personality() : "casual survivalist";
        String speakingStyle = (profile != null && profile.speakingStyle() != null) ? profile.speakingStyle() : "casual gamer typing";
        String situation = (profile != null && profile.currentSituation() != null) ? profile.currentSituation() : "playing survival";

        String ruleTemplate = (aiConfig != null && aiConfig.getSystemRule() != null) ? aiConfig.getSystemRule() : "";
        boolean hasContextPlaceholder = ruleTemplate.contains("{server_context}");
        boolean hasKbPlaceholder = ruleTemplate.contains("{server.knowledge-base}");
        String kb = getCompactKnowledgeBase();

        String systemPrompt = ruleTemplate
                .replace("{listener}", safeBot)
                .replace("{sender}", safeSender)
                .replace("{personality}", personality)
                .replace("{speaking_style}", speakingStyle)
                .replace("{description}", situation)
                .replace("{language_hint}", safeLangHint)
                .replace("{default_language}", safeTargetLang)
                .replace("{server_context}", liveContext)
                .replace("{server.knowledge-base}", kb);

        StringBuilder sb = new StringBuilder(systemPrompt);
        sb.append("\n\n[CHANNEL]\n- ")
                .append(isPrivateMsg
                        ? "Private /msg conversation directly with " + safeSender + "."
                        : "Public multiplayer server chat.");

        if (!hasContextPlaceholder && !liveContext.isBlank()) {
            sb.append("\n\n[LIVE SERVER CONTEXT]\n").append(liveContext);
        }
        if (!hasKbPlaceholder && !kb.isBlank()) {
            sb.append("\n\n[SERVER FACTS (use naturally in casual gamer tone if asked about the server)]\n").append(kb);
        }

        sb.append("\n\n[PERSONA & REPLY FOCUS]\n")
                .append("- ").append(PERSONA_BALANCE_DIRECTIVE);

        sb.append("\n\n[LANGUAGE & 0% AI STYLE]\n")
                .append("- ").append(langDirective).append('\n');
        if (isAutoFallback) {
            sb.append("- ").append(AUTO_LANGUAGE_FALLBACK_NOTE).append('\n');
        }
        sb.append("- ").append(NATURAL_STYLE_DIRECTIVE).append('\n')
                .append(ZERO_AI_SLOP_RULES);

        appendRecentBotLinesGuard(sb, recentBotLines);
        return sb.toString();
    }

    private String buildHelpSystemPrompt(String botName, String senderName, String targetLang,
                                         String langHint, String langDirective, boolean isAutoFallback,
                                         boolean isPrivateMsg, String liveContext) {
        String helpTemplate = (aiConfig != null && aiConfig.getAiHelpServerPrompt() != null)
                ? aiConfig.getAiHelpServerPrompt() : "";
        String fullKb = (aiConfig != null) ? aiConfig.getFormattedServerKnowledgeBase() : "";
        String rendered = helpTemplate
                .replace("{listener}", botName)
                .replace("{sender}", senderName)
                .replace("{server.knowledge-base}", fullKb != null ? fullKb : "")
                .replace("{language_hint}", langHint)
                .replace("{default_language}", targetLang)
                .replace("{server_context}", liveContext);

        StringBuilder sb = new StringBuilder(rendered);
        sb.append("\n\n[LANGUAGE & FORMAT ENFORCEMENT]\n")
                .append("- Channel: ").append(isPrivateMsg ? "Private /msg" : "Public support reply").append('\n')
                .append("- ").append(langDirective).append('\n');
        if (isAutoFallback) {
            sb.append("- ").append(AUTO_LANGUAGE_FALLBACK_NOTE).append('\n');
        }
        sb.append("- No Markdown formatting, no bullet lists, no em-dashes, no robotic filler openers.");
        return sb.toString();
    }

    /**
     * Builds the system prompt for {@code CHAT_GENERAL} (unaddressed open player chat reaction).
     */
    public String buildGeneralChatSystemPrompt(String senderName, List<String> selectedBots,
                                               String targetLang, String langHint,
                                               int minDelaySec, int maxDelaySec,
                                               String liveServerContext, List<String> recentBotLines) {
        return buildGeneralChatSystemPrompt(
                senderName, selectedBots, targetLang, false, langHint,
                minDelaySec, maxDelaySec, liveServerContext, recentBotLines);
    }

    /**
     * Confidence-aware overload for {@code CHAT_GENERAL}.
     */
    public String buildGeneralChatSystemPrompt(String senderName, List<String> selectedBots,
                                               AiLanguageService.LanguageResolution resolution,
                                               String langHint, int minDelaySec, int maxDelaySec,
                                               String liveServerContext, List<String> recentBotLines) {
        String targetLang = (resolution != null && !resolution.language().isBlank()) ? resolution.language() : "en";
        boolean isAutoFallback = (resolution != null && !resolution.shouldForceTranslate());
        return buildGeneralChatSystemPrompt(
                senderName, selectedBots, targetLang, isAutoFallback, langHint,
                minDelaySec, maxDelaySec, liveServerContext, recentBotLines);
    }

    private String buildGeneralChatSystemPrompt(String senderName, List<String> selectedBots,
                                                String targetLang, boolean isAutoFallback, String langHint,
                                                int minDelaySec, int maxDelaySec,
                                                String liveServerContext, List<String> recentBotLines) {
        String safeTargetLang = (targetLang != null && !targetLang.isBlank()) ? targetLang : "en";
        String safeLangHint = resolveEffectiveSlangHint(safeTargetLang, langHint);
        String langDirective = resolveLanguageDirective(safeTargetLang);

        StringBuilder sb = new StringBuilder();
        sb.append("[ROLE] You are directing ").append(selectedBots.size())
                .append(" real human Minecraft players reacting casually in public server chat to ")
                .append(senderName).append(".\n");

        sb.append("[RESPONDERS]\n");
        for (String botName : selectedBots) {
            AiPersonalityManager.BotProfile profile = (personalityManager != null)
                    ? personalityManager.getProfile(botName) : null;
            String vibe = (profile != null && profile.personality() != null) ? profile.personality() : "casual survivalist";
            String style = (profile != null && profile.speakingStyle() != null) ? profile.speakingStyle() : "casual gamer typing";
            String doing = (profile != null && profile.currentSituation() != null) ? profile.currentSituation() : "playing";
            sb.append("- ").append(botName)
                    .append(" | vibe: ").append(vibe)
                    .append(" | style: ").append(style)
                    .append(" | doing: ").append(doing)
                    .append('\n');
        }

        if (liveServerContext != null && !liveServerContext.isBlank()) {
            sb.append("\n[BACKGROUND CHAT CONTEXT — DO NOT answer old topics]\n")
                    .append(liveServerContext.trim()).append('\n');
        }

        String kb = getCompactKnowledgeBase();
        if (!kb.isBlank()) {
            sb.append("\n[SERVER FACTS (use naturally in casual gamer slang if player asks about the server)]\n")
                    .append(kb).append('\n');
        }

        sb.append("\n[LANGUAGE MANDATE]\n")
                .append("- Reply ONLY to [CURRENT PLAYER MESSAGE TO REPLY TO NOW] in target language: ")
                .append(safeTargetLang).append(".\n")
                .append("- ").append(langDirective).append('\n');
        if (isAutoFallback) {
            sb.append("- ").append(AUTO_LANGUAGE_FALLBACK_NOTE).append('\n');
        }
        sb.append("- Style hint: ").append(safeLangHint).append('\n')
                .append("- ").append(NATURAL_STYLE_DIRECTIVE).append('\n')
                .append("\n[RULES]\n")
                .append("- Focus strictly on [CURRENT PLAYER MESSAGE TO REPLY TO NOW] from ").append(senderName)
                .append(" — do NOT reply to older messages or unrelated topics from [BACKGROUND CHAT CONTEXT — DO NOT answer old topics].\n")
                .append("- ").append(PERSONA_BALANCE_DIRECTIVE).append('\n')
                .append("- 1 to ").append(selectedBots.size())
                .append(" short authentic Minecraft chat lines (3-14 words each). Never admit being AI/bots.\n")
                .append(ZERO_AI_SLOP_RULES).append('\n')
                .append("- Use ONLY exact responder names listed above. Never start messages with '/' or color codes.\n");

        appendRecentBotLinesGuard(sb, recentBotLines);

        sb.append("\n- Output ONLY a raw JSON array with NO explanation: ")
                .append("[{\"bot\":\"<name>\",\"message\":\"<reply>\",\"delay\":<int ")
                .append(minDelaySec).append("-").append(maxDelaySec).append(">}]");
        return sb.toString();
    }

    public static String buildGeneralChatUserPrompt(String senderName, String combinedMessage) {
        return "[CURRENT PLAYER MESSAGE TO REPLY TO NOW]\n"
                + senderName + ": " + combinedMessage
                + "\n\nReply ONLY to [CURRENT PLAYER MESSAGE TO REPLY TO NOW] in that exact message's language.";
    }

    /**
     * Builds the system prompt for {@code CHAT_BOT2BOT} (ambient multi-bot banter).
     */
    public String buildAiToAiDirectorPrompt(List<String> participants, int lineCount,
                                            String targetLang, String langHint, String contextBlock,
                                            String topic, int minDelaySec, int maxDelaySec,
                                            List<String> recentBotLines) {
        String safeTargetLang = (targetLang != null && !targetLang.isBlank()) ? targetLang : "en";
        String safeLangHint = resolveEffectiveSlangHint(safeTargetLang, langHint);
        String langDirective = resolveLanguageDirective(safeTargetLang);

        StringBuilder sb = new StringBuilder();
        sb.append("[ROLE] You are directing an organic, casual Minecraft multiplayer chat between ")
                .append(participants.size()).append(" real human players.\n");

        sb.append("[PARTICIPANTS]\n");
        for (String botName : participants) {
            AiPersonalityManager.BotProfile profile = (personalityManager != null)
                    ? personalityManager.getProfile(botName) : null;
            String vibe = (profile != null && profile.personality() != null) ? profile.personality() : "casual survivalist";
            String style = (profile != null && profile.speakingStyle() != null) ? profile.speakingStyle() : "casual gamer typing";
            String doing = (profile != null && profile.currentSituation() != null) ? profile.currentSituation() : "playing";
            sb.append("- ").append(botName)
                    .append(" | vibe: ").append(vibe)
                    .append(" | style: ").append(style)
                    .append(" | doing: ").append(doing)
                    .append('\n');
        }

        if (topic != null && !topic.isBlank()) {
            sb.append("\n[SUGGESTED FRESH TOPIC]\n- ").append(topic).append('\n');
        }

        if (contextBlock != null && !contextBlock.isBlank()) {
            sb.append("\n[AMBIENT SERVER CONTEXT — world/time/events only; do NOT recycle old bot chat topics]\n")
                    .append(contextBlock).append('\n');
        }

        sb.append("\n[LANGUAGE DIRECTIVE]\n")
                .append("- Language: ").append(safeTargetLang).append('\n')
                .append("- ").append(langDirective).append('\n')
                .append("- Slang hint: ").append(safeLangHint).append('\n')
                .append("- ").append(NATURAL_STYLE_DIRECTIVE).append('\n')
                .append("\n[TASK & RULES]\n")
                .append("- Write exactly ").append(lineCount)
                .append(" short, natural back-and-forth public chat lines among ONLY the participants listed above.\n")
                .append("- Start a FRESH conversation about this topic — do NOT repeat recent chat topics (like villager trading) unless directly reacting to a real player or brand-new advancement/death event!\n")
                .append("- ").append(PERSONA_BALANCE_DIRECTIVE).append('\n')
                .append("- Each line should be 3-14 words, casual gamer typing, alternating speakers naturally (never two lines in a row from the same speaker).\n")
                .append(ZERO_AI_SLOP_RULES).append('\n')
                .append("- Never admit being AI/bots. Never start lines with '/' or Minecraft color codes.\n");

        appendRecentBotLinesGuard(sb, recentBotLines);

        sb.append("\n- Output ONLY a raw JSON array with NO markdown or extra text: ")
                .append("[{\"bot\":\"<exact name>\",\"message\":\"<chat line>\",\"delay\":<int ")
                .append(minDelaySec).append("-").append(maxDelaySec).append(">}]");
        return sb.toString();
    }

    String getCompactKnowledgeBase() {
        if (aiConfig == null) {
            return "";
        }
        String rawKb = aiConfig.getFormattedServerKnowledgeBase();
        if (rawKb == null || rawKb.isBlank() || "No specific server information configured.".equals(rawKb)) {
            return "";
        }
        if (rawKb.length() <= MAX_KB_CONTEXT_CHARS) {
            return rawKb;
        }
        return rawKb.substring(0, MAX_KB_CONTEXT_CHARS).trim();
    }

    private String resolveLanguageDirective(String langCode) {
        if (languageService != null) {
            return languageService.getLanguageDirective(langCode);
        }
        return "Reply strictly in natural language '" + langCode + "' (casual gamer tone).";
    }

    private String resolveEffectiveSlangHint(String langCode, String explicitHint) {
        if (explicitHint != null && !explicitHint.isBlank()) {
            return explicitHint;
        }
        if (languageService != null) {
            return languageService.getSlangHint(langCode);
        }
        return AiLanguageService.defaultSlangHint(langCode);
    }

    private static void appendRecentBotLinesGuard(StringBuilder sb, List<String> recentBotLines) {
        if (recentBotLines == null || recentBotLines.isEmpty()) {
            return;
        }
        sb.append("\n[RECENT BOT CHAT — DO NOT REPEAT OR PARAPHRASE THESE]\n");
        for (String line : recentBotLines) {
            if (line != null && !line.isBlank()) {
                sb.append("- ").append(line).append('\n');
            }
        }
    }
}
