package org.phantam.fozminespoofcore;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.phantam.fozminespoofapi.FozmineSpoofProvider;
import org.phantam.fozminespoofapi.FozminespoofApi;
import org.phantam.fozminespoofapi.database.IFakePlayerDatabase;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.ai.AiBehaviorManager;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.chat.*;
import org.phantam.fozminespoofcore.chat.ai.AiChatProcessor;
import org.phantam.fozminespoofcore.chat.ai.AiLanguageService;
import org.phantam.fozminespoofcore.chat.ai.AiPersonalityManager;
import org.phantam.fozminespoofcore.chat.ai.AiTrafficController;
import org.phantam.fozminespoofcore.chat.ai.ServerContextTracker;
import org.phantam.fozminespoofcore.commands.CommandManager;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.config.ChatConfig;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.config.InteractiveMessageConfig;
import org.phantam.fozminespoofcore.config.JoinMessageConfig;
import org.phantam.fozminespoofcore.database.DatabaseCredentialFactory;
import org.phantam.fozminespoofcore.database.DatabaseManager;
import org.phantam.fozminespoofcore.database.SQLiteDatabaseManager;
import org.phantam.fozminespoofcore.listener.*;
import org.phantam.fozminespoofcore.manager.*;
import org.phantam.fozminespoofcore.tasks.DeathAdvancementSimulator;
import org.phantam.fozminespoofcore.tasks.KeepAliveTask;
import org.phantam.fozminespoofcore.tasks.PingJitterTask;
import org.phantam.fozminespoofcore.tasks.ProxySyncTask;
import org.phantam.fozminespoofcore.utils.ColorUtils;
import org.phantam.fozminespoofcore.utils.NMSBridgeLoader;
import org.phantam.fozminespoofcore.world.VoidWorldFactory;

import java.io.File;
import java.util.logging.Level;

/**
 * Main plugin class for FozmineSpoof Core.
 * Orchestrates fake player lifecycle, AI chat simulation, packet bridging, and database operations.
 */
public class FozmineSpoofCore extends JavaPlugin {

    private ConfigManager configManager;
    private FozminespoofApi bridge;
    private IFakePlayerDatabase database;
    private FakePlayerManager fakePlayerManager;
    private MessageLoader messageLoader;
    private ChatScheduler chatScheduler;
    private BotLifecycleManager botLifecycleManager;
    private RankWeightManager rankWeightManager;
    private JoinMessageConfig joinMessageConfig;
    private JoinChatProcessor joinChatProcessor;
    private InteractiveMessageConfig interactiveMessageConfig;
    private AiBehaviorConfig aiBehaviorConfig;
    private AiConfig aiConfig;
    private AiLanguageService aiLanguageService;
    private AiTrafficController aiTrafficController;
    private ServerContextTracker serverContextTracker;
    private AiPersonalityManager aiPersonalityManager;
    private AiChatProcessor aiChatProcessor;
    private AiHelperBotManager aiHelperBotManager;
    private ChatTabCompleteListener chatTabCompleteListener;
    private AiBehaviorManager aiBehaviorManager;
    private SkinManager skinManager;
    private PingJitterTask pingJitterTask;

    private BukkitTask keepAliveTaskHandle;
    private BukkitTask pingJitterTaskHandle;
    private BukkitTask simulatorTaskHandle;
    private volatile BukkitTask proxySyncTaskHandle;

    @Override
    public void onEnable() {
        printStartupBanner();
        DebugLogger.log(getLogger(), "FozmineSpoofCore: onEnable() starting");

        try {
            logConsole("&#00F2FE[1/8] &#3B82F6Loading configuration engine...");
            this.saveDefaultConfig();
            this.configManager = new ConfigManager(this);
            DebugLogger.setDebugEnabled(configManager.isDebug());
            logConsole("&#00F2FE[1/8] &#10B981Configuration loaded! Debug Mode: " + (configManager.isDebug() ? "&#F59E0BENABLED" : "&#9CA3AFDISABLED"));

            completePluginInitialization();

        } catch (Exception | LinkageError e) {
            DebugLogger.log(getLogger(), "FozmineSpoofCore: fatal error during enable: %s", e.getMessage());
            logConsole("&#EF4444✖ Fatal exception caught during startup procedure!");
            getLogger().log(Level.SEVERE, "[FozmineSpoofCore] Details: " + e.getMessage(), e);
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    private void completePluginInitialization() {
        try {
            logConsole("&#00F2FE[2/8] &#3B82F6Detecting server NMS architecture...");
            this.bridge = NMSBridgeLoader.loadBridge(this.getLogger());
            if (this.bridge == null) {
                disablePluginDueToError("Failed to initialize NMS Bridge module for this Minecraft version.");
                return;
            }
            FozmineSpoofProvider.register(this.bridge);
            logConsole("&#00F2FE[2/8] &#10B981NMS Core Bridge hooked and provider registered.");

            logConsole("&#00F2FE[3/8] &#3B82F6Connecting to storage engine...");
            this.database = createDatabase();
            this.database.setup();
            this.skinManager = new SkinManager(this);
            logConsole("&#00F2FE[3/8] &#10B981Database storage engine initialized and ready.");

            logConsole("&#00F2FE[4/8] &#3B82F6Initializing FakePlayer Registry, Lifecycle & Rank Weight Manager...");
            this.fakePlayerManager = new FakePlayerManager(this, this.database);
            this.botLifecycleManager = new BotLifecycleManager(this, this.fakePlayerManager, this.configManager);
            this.fakePlayerManager.setLifecycleManager(this.botLifecycleManager);
            this.rankWeightManager = new RankWeightManager(this);
            logConsole("&#00F2FE[4/8] &#10B981Manager subsystem linked.");

            logConsole("&#00F2FE[5/8] &#3B82F6Checking isolated Bot World environment...");
            VoidWorldFactory.createVoidWorld(this, configManager.getBotWorldName());
            logConsole("&#00F2FE[5/8] &#10B981Isolated Void World '" + configManager.getBotWorldName() + "' confirmed.");

            logConsole("&#00F2FE[6/8] &#3B82F6Setting up Chat Simulation Engine & Interceptors...");
            setupChatSystem();
            this.aiBehaviorManager = new AiBehaviorManager(this);
            this.aiBehaviorManager.start();
            registerExternalExtensions();
            logChatEngineStatus();
            emitStartupAiDebugSummary();

            logConsole("&#00F2FE[7/8] &#3B82F6Starting KeepAlive, Ping Jitter, Simulator and Proxy Schedulers...");
            startKeepAliveTask();
            startPingJitterScheduler();
            startSimulatorScheduler();
            syncProxyTaskState();

            logConsole("&#00F2FE[7/8] &#10B981Background schedulers started.");

            if (this.botLifecycleManager != null) {
                logConsole("&#00F2FE[8/8] &#3B82F6Pre-populating database & spawning baseline bot allocation...");
                this.botLifecycleManager.initializeAndSpawn();
            }

            logConsole("&#10B981✔ FozmineSpoof System successfully enabled and fully operational!");

        } catch (Exception | LinkageError e) {
            DebugLogger.log(getLogger(), "FozmineSpoofCore: fatal error during feature load: %s", e.getMessage());
            logConsole("&#EF4444✖ Fatal exception caught during feature initialization!");
            getLogger().log(Level.SEVERE, "[FozmineSpoofCore] Details: " + e.getMessage(), e);
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    @Override
    public void onDisable() {
        logConsole("&#F59E0B⚡ Gracefully shutting down FozmineSpoof core subsystems...");
        DebugLogger.log(getLogger(), "FozmineSpoofCore: onDisable() starting");

        if (keepAliveTaskHandle != null) {
            keepAliveTaskHandle.cancel();
            keepAliveTaskHandle = null;
        }
        if (pingJitterTaskHandle != null) {
            pingJitterTaskHandle.cancel();
            pingJitterTaskHandle = null;
        }
        if (simulatorTaskHandle != null) {
            simulatorTaskHandle.cancel();
            simulatorTaskHandle = null;
        }
        stopProxySyncTask();

        if (this.chatScheduler != null) {
            try {
                this.chatScheduler.stop();
                logConsole("&#00F2FE  ▪ &#9CA3AFChat Scheduler stopped.");
            } catch (Exception e) {
                DebugLogger.log(getLogger(), "FozmineSpoofCore: error stopping chat scheduler: %s", e.getMessage());
            }
        }

        if (this.serverContextTracker != null) {
            try {
                this.serverContextTracker.stop();
                logConsole("&#00F2FE  ▪ &#9CA3AFServer Context Tracker stopped.");
            } catch (Exception e) {
                DebugLogger.log(getLogger(), "FozmineSpoofCore: error stopping server context tracker: %s", e.getMessage());
            }
        }

        if (this.aiTrafficController != null) {
            try {
                this.aiTrafficController.shutdown();
                logConsole("&#00F2FE  ▪ &#9CA3AFAI Traffic Controller shut down.");
            } catch (Exception e) {
                DebugLogger.log(getLogger(), "FozmineSpoofCore: error shutting down AI traffic controller: %s", e.getMessage());
            }
        }

        if (this.aiChatProcessor != null) {
            try {
                this.aiChatProcessor.shutdown();
                logConsole("&#00F2FE  ▪ &#9CA3AFAI Chat Processor shut down.");
            } catch (Exception e) {
                DebugLogger.log(getLogger(), "FozmineSpoofCore: error shutting down AI chat processor: %s", e.getMessage());
            }
        }

        if (this.botLifecycleManager != null) {
            try {
                this.botLifecycleManager.shutdown();
            } catch (Exception e) {
                DebugLogger.log(getLogger(), "FozmineSpoofCore: error shutting down lifecycle manager: %s", e.getMessage());
            }
        }

        if (this.aiBehaviorManager != null) {
            try {
                this.aiBehaviorManager.shutdown();
                logConsole("&#00F2FE  ▪ &#9CA3AFAI Behavior Engine shut down.");
            } catch (Exception e) {
                DebugLogger.log(getLogger(), "FozmineSpoofCore: error shutting down AI behavior manager: %s", e.getMessage());
            }
        }

        // Cancel any remaining repeating/delayed/async tasks owned by this plugin before tearing down bots & DB
        Bukkit.getScheduler().cancelTasks(this);

        if (this.fakePlayerManager != null) {
            try {
                this.fakePlayerManager.despawnAllOnShutdown();
                logConsole("&#00F2FE  ▪ &#10B981All active fake player entities despawned safely.");
            } catch (Exception e) {
                getLogger().log(Level.SEVERE, "[FozmineSpoofCore] Error despawning bots on shutdown: " + e.getMessage(), e);
            }
        }

        if (this.rankWeightManager != null) {
            try {
                this.rankWeightManager.clearAll();
            } catch (Exception e) {
                DebugLogger.log(getLogger(), "FozmineSpoofCore: error clearing rank attachments: %s", e.getMessage());
            }
        }

        if (this.skinManager != null) {
            try {
                this.skinManager.shutdown();
            } catch (Exception e) {
                DebugLogger.log(getLogger(), "FozmineSpoofCore: error shutting down skin manager: %s", e.getMessage());
            }
        }

        if (this.database != null) {
            try {
                this.database.close();
                logConsole("&#00F2FE  ▪ &#10B981Database connection safely closed.");
            } catch (Exception e) {
                getLogger().log(Level.WARNING, "[FozmineSpoofCore] Error closing database: " + e.getMessage(), e);
            }
        }

        if (FozmineSpoofProvider.isRegistered()) {
            FozmineSpoofProvider.unregister();
        }

        logConsole("&#EF4444✖ FozmineSpoof disabled successfully.");
        DebugLogger.log(getLogger(), "FozmineSpoofCore: onDisable() completed");
    }

    private IFakePlayerDatabase createDatabase() {
        String tableName = DatabaseCredentialFactory.getSafeTableName(configManager.getRawDatabaseName());

        if (configManager.isDatabaseEnabled()) {
            logConsole("&#00F2FE  ▪ &#3B82F6Storage Engine: &#F59E0BMySQL Remote Database");
            DatabaseCredentialFactory.DatabaseCredentials credentials = DatabaseCredentialFactory.createCredentials(this);
            return new DatabaseManager(credentials, tableName);
        } else {
            logConsole("&#00F2FE  ▪ &#3B82F6Storage Engine: &#10B981SQLite Local Database (fozminespoof.db)");
            String dbPath = getDataFolder().getAbsolutePath() + File.separator + "fozminespoof.db";
            if (tableName == null || tableName.isEmpty()) {
                tableName = "fozminespoof";
            }
            return new SQLiteDatabaseManager(dbPath, tableName);
        }
    }

    private void setupChatSystem() {
        this.messageLoader = new MessageLoader(this);
        this.messageLoader.loadMessages();

        this.joinMessageConfig = new JoinMessageConfig(this);
        this.interactiveMessageConfig = new InteractiveMessageConfig(this);

        TranslatorService translator = new TranslatorService();
        this.aiBehaviorConfig = new AiBehaviorConfig(this, null);
        this.aiConfig = new AiConfig(this, this.configManager, this.aiBehaviorConfig);
        this.aiLanguageService = new AiLanguageService(this.configManager, translator, getLogger());
        this.aiTrafficController = new AiTrafficController(this.aiConfig, getLogger());
        this.serverContextTracker = new ServerContextTracker(this);
        this.serverContextTracker.start();
        this.aiPersonalityManager = new AiPersonalityManager(this);
        this.aiChatProcessor = new AiChatProcessor(this, this.aiConfig, this.aiPersonalityManager, this.aiLanguageService);

        // Initial helper bot spawn is deferred until BotLifecycleManager finishes loading the DB cache
        this.aiHelperBotManager = new AiHelperBotManager(this, aiConfig);

        this.chatScheduler = new ChatScheduler(
                this,
                this.fakePlayerManager,
                this.messageLoader,
                this.configManager
        );
        this.chatScheduler.start(this.configManager.getChatConfig());

        this.joinChatProcessor = new JoinChatProcessor(
                this,
                new BotSelector(this.fakePlayerManager, getLogger()),
                new BotChatProcessor(this, this.fakePlayerManager, this.configManager)
        );

        InteractiveChatListener interactiveListener = new InteractiveChatListener(
                this,
                new BotSelector(this.fakePlayerManager, getLogger()),
                new BotChatProcessor(this, this.fakePlayerManager, this.configManager),
                translator
        );
        getServer().getPluginManager().registerEvents(interactiveListener, this);
        this.chatTabCompleteListener = new ChatTabCompleteListener(this);
        getServer().getPluginManager().registerEvents(this.chatTabCompleteListener, this);
        ServerListPingListener.registerIfSupported(this);

        AiChatListener aiListener = new AiChatListener(
                this,
                this.aiConfig,
                this.aiChatProcessor,
                new BotSelector(this.fakePlayerManager, getLogger())
        );
        getServer().getPluginManager().registerEvents(aiListener, this);

        PrivateMessageListener pmListener = new PrivateMessageListener(
                this,
                this.aiConfig,
                this.aiChatProcessor
        );
        getServer().getPluginManager().registerEvents(pmListener, this);
        this.aiChatProcessor.setPmReplyCallback(pmListener::recordPmPartner);
    }

    private void logChatEngineStatus() {
        ChatConfig chatConfig = (this.configManager != null) ? this.configManager.getChatConfig() : null;
        if (chatConfig == null || !chatConfig.isEnabled()) {
            logConsole("&#00F2FE[6/8] &#9CA3AFChat Engine & Commands registered (Mode: DISABLED — chat-system.enable is false).");
        } else if (chatConfig.isAiMode() && this.aiConfig != null) {
            String helperSuffix = (this.aiConfig.isAiHelpEnabled() && this.aiConfig.getAiHelpBotName() != null
                    && !this.aiConfig.getAiHelpBotName().isBlank())
                    ? " | Helper: " + this.aiConfig.getAiHelpBotName()
                    : "";
            logConsole("&#00F2FE[6/8] &#10B981Chat Engine & Commands registered (Mode: AI | Provider: "
                    + this.aiConfig.getModelProvider() + " | Model: " + this.aiConfig.getActiveModelName()
                    + helperSuffix + ").");
        } else {
            logConsole("&#00F2FE[6/8] &#10B981Chat Engine & Commands registered (Mode: NORMAL — set chat-system.mode: \"ai\" in config.yml to enable AI chat).");
        }

        if (this.aiConfig != null) {
            for (String warning : this.aiConfig.collectDiagnostics()) {
                getLogger().warning("[AI] " + warning);
            }
        }
    }

    private void registerExternalExtensions() {
        if (getCommand("spoof") != null) {
            CommandManager commandManager = new CommandManager(this);
            getCommand("spoof").setExecutor(commandManager);
            getCommand("spoof").setTabCompleter(commandManager);
        }

        getServer().getPluginManager().registerEvents(new PluginListInterceptor(configManager, this), this);
        getServer().getPluginManager().registerEvents(new BotJoinQuitListener(this), this);
    }

    private void startKeepAliveTask() {
        if (keepAliveTaskHandle != null) {
            keepAliveTaskHandle.cancel();
        }
        keepAliveTaskHandle = new KeepAliveTask(this).runTaskTimer(this, 100L, 200L);
    }

    private void startPingJitterScheduler() {
        if (pingJitterTaskHandle != null) {
            pingJitterTaskHandle.cancel();
        }
        this.pingJitterTask = new PingJitterTask(this);
        if (this.fakePlayerManager != null) {
            this.fakePlayerManager.setPingJitterTask(this.pingJitterTask);
        }
        pingJitterTaskHandle = this.pingJitterTask.runTaskTimer(this, 100L, 60L);
    }

    private void startSimulatorScheduler() {
        if (simulatorTaskHandle != null) {
            simulatorTaskHandle.cancel();
        }
        DeathAdvancementSimulator simulator = new DeathAdvancementSimulator(this, new BotSelector(this.fakePlayerManager, getLogger()));
        simulatorTaskHandle = simulator.runTaskTimer(this, 12000L, 18000L);
    }

    /**
     * Synchronizes the proxy synchronization scheduler with the current configuration.
     * Safe to invoke both during startup and on {@code /spoof reload}.
     */
    public synchronized void syncProxyTaskState() {
        if (this.configManager != null && this.configManager.isProxyEnable() && this.database != null) {
            if (this.proxySyncTaskHandle == null || this.proxySyncTaskHandle.isCancelled()) {
                int initialDelaySeconds = this.configManager.getProxyUpdateInterval();
                this.proxySyncTaskHandle = new ProxySyncTask(
                        this,
                        this.database,
                        this.configManager,
                        nextHandle -> this.proxySyncTaskHandle = nextHandle
                ).runTaskLaterAsynchronously(this, Math.max(20L, initialDelaySeconds * 20L));
                logConsole("&#00F2FE[Proxy Bridge] &#10B981Proxy synchronization bridge enabled (Sync Interval: " + initialDelaySeconds + "s).");
            }
        } else {
            stopProxySyncTask();
            logConsole("&#00F2FE[Proxy Bridge] &#9CA3AFProxy synchronization bridge is disabled.");
        }
    }

    private synchronized void stopProxySyncTask() {
        if (this.proxySyncTaskHandle != null) {
            this.proxySyncTaskHandle.cancel();
            this.proxySyncTaskHandle = null;
        }
    }

    private void disablePluginDueToError(String reason) {
        logConsole("&#EF4444==========================================================");
        logConsole("&#EF4444  CRITICAL INITIALIZATION ERROR:");
        logConsole("&#EF4444  " + reason);
        logConsole("&#EF4444  Disabling plugin to prevent data corruption.");
        logConsole("&#EF4444==========================================================");
        getServer().getPluginManager().disablePlugin(this);
    }

    private void printStartupBanner() {
        Bukkit.getConsoleSender().sendMessage(ColorUtils.colorize(
                "&#00F2FE\n" +
                        "&#00F2FE     ______                      _                 _____                     ______    \n" +
                        "&#3B82F6    / ____/___  ____  ____ ___  (_)___  ___       / ___/____   ____  ____   / ____/    \n" +
                        "&#3B82F6   / /_  / __ \\/_  / / __ `__ \\/ / __ \\/ _ \\      \\__ \\/ __ \\ / __ \\/ __ \\ / /_        \n" +
                        "&#4FACFE  / __/ / /_/ / / /_/ / / / / / / / / /  __/     ___/ / /_/ // /_/ / /_/ // /_/        \n" +
                        "&#4FACFE /_/    \\____/ /___/_/ /_/ /_/_/_/ /_/\\___/    /____/ .___/ \\____/\\____/ /_/           \n" +
                        "&#00F2FE                                                  /_/                                  \n" +
                        "&#10B981                        FozmineSpoof Core v" + getDescription().getVersion() + "\n" +
                        "&#9CA3AF                    Ultra-Realistic FakePlayer Solution\n"
        ));
    }

    public void logConsole(String message) {
        Bukkit.getConsoleSender().sendMessage(ColorUtils.colorize("&#00F2FE[FozmineSpoof] " + message));
    }

    private void emitStartupAiDebugSummary() {
        ChatConfig chatConfig = (this.configManager != null) ? this.configManager.getChatConfig() : null;
        String translationTarget = (chatConfig != null) ? chatConfig.getTranslationTarget() : "auto";
        String fallbackLang = (chatConfig != null) ? chatConfig.getFallbackLanguage() : "en";
        String provider = (this.aiConfig != null) ? this.aiConfig.getModelProvider() : "GEMINI";
        String model = (this.aiConfig != null) ? this.aiConfig.getActiveModelName() : "";
        boolean keyConfigured = (this.aiConfig != null) && this.aiConfig.hasConfiguredApiKey();
        boolean behaviorEnabled = (this.aiBehaviorConfig != null) && this.aiBehaviorConfig.isEnabled();

        AiDebugTracer.trace(AiDebugTracer.Category.CONFIG, getLogger(),
                "Startup summary: debug=%s, chatMode=%s, translationTarget=%s, fallbackLang=%s, provider=%s, model=%s, keyConfigured=%s, aiBehaviorEnabled=%s",
                this.configManager != null && this.configManager.isDebug(),
                chatConfig != null ? chatConfig.getMode() : "normal",
                translationTarget,
                fallbackLang,
                provider,
                model,
                keyConfigured,
                behaviorEnabled);
    }

    public FozminespoofApi getBridge() { return this.bridge; }
    public ConfigManager getConfigManager() { return this.configManager; }
    public IFakePlayerDatabase getFakePlayerDatabase() { return this.database; }
    public FakePlayerManager getFakePlayerManager() { return this.fakePlayerManager; }
    public MessageLoader getMessageLoader() { return this.messageLoader; }
    public ChatScheduler getChatScheduler() { return this.chatScheduler; }
    public BotLifecycleManager getBotLifecycleManager() { return botLifecycleManager; }
    public RankWeightManager getRankWeightManager() { return rankWeightManager; }
    public JoinMessageConfig getJoinMessageConfig() { return joinMessageConfig; }
    public JoinChatProcessor getJoinChatProcessor() { return joinChatProcessor; }
    public InteractiveMessageConfig getInteractiveMessageConfig() { return interactiveMessageConfig; }
    public AiBehaviorConfig getAiBehaviorConfig() { return aiBehaviorConfig; }
    public AiConfig getAiConfig() { return aiConfig; }
    public AiLanguageService getAiLanguageService() { return aiLanguageService; }
    public AiTrafficController getAiTrafficController() { return aiTrafficController; }
    public ServerContextTracker getServerContextTracker() { return serverContextTracker; }
    public AiPersonalityManager getAiPersonalityManager() { return aiPersonalityManager; }
    public AiChatProcessor getAiChatProcessor() { return aiChatProcessor; }
    public AiHelperBotManager getAiHelperBotManager() { return aiHelperBotManager; }
    public ChatTabCompleteListener getChatTabCompleteListener() { return chatTabCompleteListener; }
    public AiBehaviorManager getAiBehaviorManager() { return aiBehaviorManager; }
    public SkinManager getSkinManager() { return skinManager; }
    public PingJitterTask getPingJitterTask() { return pingJitterTask; }
}
