package fapi;

import config.Configure;
import config.Settings;
import config.Starter;
import data.feipData.ApiGroupType;
import data.feipData.Service;
import fapi.service.FapiServer;
import fudp.node.FudpNode;
import fudp.node.NodeConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.BindException;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * FAPI服务统一启动器
 * <p>
 * 提供简化的服务启动流程，替代原有复杂的 Starter 类。
 * <p>
 * 主要职责：
 * 1. 加载配置和认证
 * 2. 初始化必需的外部服务客户端
 * 3. 加载链上服务信息
 * 4. 创建和启动 FapiServer
 */
public class ServiceBootstrap {
    private static final Logger log = LoggerFactory.getLogger(ServiceBootstrap.class);
    
    private ServiceBootstrap() {
        // 工具类，禁止实例化
    }
    
    /**
     * 启动FAPI服务端
     * 
     * @param config 启动配置
     * @return FapiServer实例，失败返回null
     */
    public static FapiServer bootstrapServer(ServiceBootstrapStarter config) {
        BufferedReader br = config.getBr();
        if (br == null) {
            log.error("BufferedReader is required");
            return null;
        }
        
        try {
            // 1. 加载配置文件并验证密码
            Configure.loadConfig(br);
            Configure configure = Configure.checkPassword(br);
            if (configure == null) {
                log.error("Failed to authenticate");
                return null;
            }
            byte[] symkey = configure.getSymkey();
            
            // 2. 选择服务
            String sid = configure.chooseSid(config.getServiceType());
            
            // 3. 加载或创建 Settings
            Settings settings = loadOrCreateSettings(sid, config, configure);

            // A service exported to another host, or imported with DISK files still missing, must not start.
            String blocker = fapi.migrate.ServerMigration.startBlocker(settings.getDbDir(), settings.getMainFid(), sid);
            if (blocker != null) {
                System.out.println("\n" + blocker);
                log.error(blocker);
                return null;
            }

            // 4. 初始化必需的外部服务（ES, NASA_RPC 等）
            settings.setBootstrapping(true);
            initializeExternalServices(settings, symkey, configure);
            settings.setBootstrapping(false);

            // An imported full server waits for its local parsers to reach the block the balances were exported at.
            String chainBlocker = checkImportedChainHeight(settings, sid);
            if (chainBlocker != null) {
                System.out.println("\n" + chainBlocker);
                log.error(chainBlocker);
                return null;
            }

            // 5. 加载链上服务信息
            Service service = settings.loadMyService(sid, symkey, configure);
            if (service == null) {
                log.error("Failed to load service");
                return null;
            }
            
            boolean light = settings.getClient(data.feipData.ServiceType.ES) == null;
            String[] componentTypes;
            try {
                componentTypes = resolveComponentTypes(config.getComponentTypes(), service.getComponents(), light);
            } catch (IllegalStateException e) {
                System.out.println(e.getMessage());
                log.error(e.getMessage());
                return null;
            }
            if (light) {
                System.out.println("Light server: no local chain; the chain is read from "
                        + (settings.getUpstreamFapiClient() != null ? "the upstream FAPI" : "nowhere (no upstream configured)"));
            }
            
            // 7. 创建 FapiServer（会自动初始化 FapiBalanceManager）
            FapiServer server = new FapiServer(service, br, symkey, settings);
            server.initialize();
            
            // 8. 加载组件
            server.loadComponentsByTypes(componentTypes);
            
            // 9. 创建并启动 FudpNode
            FudpNode fudpNode = createAndStartFudpNode(settings, service, server);
            if (fudpNode == null) {
                log.error("Failed to start FUDP node");
                return null;
            }
            server.setFudpNode(fudpNode);
            
            // 10. 配置余额管理监听（使用 FapiServer 内置的 FapiBalanceManager）
            setupBalanceListener(fudpNode, server);

            System.out.println("\nFAPI Server started successfully");
            System.out.println("  Service SID: "+ service.getId());
            System.out.println("  Local FID: "+fudpNode.getLocalFid());
            System.out.println("  Port: "+fudpNode.getConfig().getPort());
            System.out.println("  Components:"+ String.join(", ", componentTypes));
            System.out.println("  BalanceManager:"+(server.getBalanceManager() != null ? "initialized" : "not available"));
            
            return server;
            
        } catch (Exception e) {
            log.error("Failed to bootstrap FAPI server", e);
            return null;
        }
    }
    
    /**
     * 启动FAPI客户端的FudpNode
     * 
     * @param config 启动配置
     * @return 初始化结果，包含 FudpNode 和 Settings
     */
    public static ClientBootstrapResult bootstrapClient(ServiceBootstrapStarter config) {
        BufferedReader br = config.getBr();
        if (br == null) {
            log.error("BufferedReader is required");
            return null;
        }
        
        try {
            // 1. 加载配置文件并验证密码
            Configure.loadConfig(br);
            Configure configure = Configure.checkPassword(br);
            if (configure == null) {
                log.error("Failed to authenticate");
                return null;
            }
            byte[] symkey = configure.getSymkey();
            
            // 2. 选择主FID
            String mainFid = configure.chooseMainFid(symkey);
            if (mainFid == null) {
                log.error("No FID selected");
                return null;
            }
            
            // 3. 获取私钥
            String prikeyCipher = configure.getMainCidInfoMap().get(mainFid).getPrikeyCipher();
            if (prikeyCipher == null) {
                log.error("No private key found for FID: {}", mainFid);
                return null;
            }
            
            byte[] privateKey = core.crypto.Decryptor.decryptPrikey(prikeyCipher, symkey);
            if (privateKey == null) {
                log.error("Failed to decrypt private key");
                return null;
            }
            
            // 4. 初始化客户端默认配置
            config.initializeClientDefaults();
            
            // 5. 创建 NodeConfig
            NodeConfig nodeConfig = new NodeConfig();
            // Keep NodeConfig's MTU-safe packet size: a datagram over ~1500 bytes is
            // IP-fragmented, and paths that drop fragments then lose every reply
            // bigger than one MTU, retransmitting it until the stream is abandoned.
            nodeConfig.setSocketBufferSize(4 * 1024 * 1024);
            Map<String, Object> settingMap = config.getSettingMap();
            Object clientPortObj = settingMap.get("fapiClientPort");
            int clientPort = clientPortObj instanceof Number 
                    ? ((Number) clientPortObj).intValue() 
                    : FapiDefaults.DEFAULT_FAPI_CLIENT_PORT;
            
            Object clientDataDirObj = settingMap.get("fapiClientDataDir");
            String clientDataDir = clientDataDirObj != null ? String.valueOf(clientDataDirObj) : "~/.fudp_client";
            nodeConfig.setDataDir(clientDataDir);
            
            // 6. 创建并启动 FudpNode（端口被占用时自动尝试下一个端口）
            FudpNode fudpNode = null;
            int port = clientPort;
            int maxRetries = FapiDefaults.MAX_PORT_RETRY_COUNT;
            for (int attempt = 0; attempt <= maxRetries; attempt++) {
                try {
                    nodeConfig.setPort(port);
                    fudpNode = new FudpNode(privateKey, nodeConfig);
                    fudpNode.start();
                    if (port != clientPort) {
                        log.info("Default port {} was in use, using port {} instead", clientPort, port);
                    }
                    break;
                } catch (BindException e) {
                    log.debug("Port {} is already in use, trying next port...", port);
                    if (fudpNode != null) {
                        try { fudpNode.stop(); } catch (Exception ignored) {}
                        fudpNode = null;
                    }
                    port++;
                    if (attempt == maxRetries) {
                        log.error("Failed to bind to any port in range {}-{}", clientPort, port - 1);
                        throw new BindException("All ports in range " + clientPort + "-" + (port - 1) + " are in use");
                    }
                }
            }
            
            log.info("FAPI Client FudpNode started");
            log.info("  Local FID: {}", fudpNode.getLocalFid());
            log.info("  Port: {}", fudpNode.getConfig().getPort());
            
            // 7. 创建简化的 Settings（仅包含必要信息）
            Settings settings = createClientSettings(configure, mainFid, config, symkey);
            settings.setMyPrikeyCipher(prikeyCipher);
            
            return new ClientBootstrapResult(fudpNode, settings, symkey, configure);
            
        } catch (Exception e) {
            log.error("Failed to bootstrap FAPI client", e);
            return null;
        }
    }
    
    /**
     * 客户端启动结果
     */
    public static class ClientBootstrapResult {
        private final FudpNode fudpNode;
        private final Settings settings;
        private final byte[] symkey;
        private final Configure configure;
        
        public ClientBootstrapResult(FudpNode fudpNode, Settings settings, byte[] symkey, Configure configure) {
            this.fudpNode = fudpNode;
            this.settings = settings;
            this.symkey = symkey;
            this.configure = configure;
        }
        
        public FudpNode getFudpNode() {
            return fudpNode;
        }
        
        public Settings getSettings() {
            return settings;
        }
        
        public byte[] getSymkey() {
            return symkey;
        }
        
        public Configure getConfigure() {
            return configure;
        }
        
        public void cleanup() {
            if (fudpNode != null) {
                try {
                    fudpNode.stop();
                } catch (Exception e) {
                    log.warn("Error stopping FudpNode", e);
                }
            }
            if (settings != null) {
                try {
                    settings.close();
                } catch (Exception e) {
                    log.warn("Error closing settings", e);
                }
            }
        }
    }
    
    // ==================== 辅助方法 ====================
    
    private static Settings loadOrCreateSettings(String sid, ServiceBootstrapStarter starter, Configure configure) {
        Settings settings = null;
        if (sid != null) {
            settings = Settings.loadSettings(null, sid);
        }
        if (settings == null) {
            // 初始化服务端默认配置
            starter.initializeServerDefaults(configure.getBr());
            
            settings = new Settings(configure, starter.getServiceType(), starter.getSettingMap(),
                starter.getModules());
        }
        return settings;
    }
    
    /**
     * After an import, the balance store remembers the last block seen on the old host. If this
     * host's Elasticsearch is behind it, the recharge scanner would read the lag as a rollback and
     * reverse recent recharges, so the start is refused until FchParser has caught up.
     * Light servers read the chain from their upstream, which is already current.
     */
    static String checkImportedChainHeight(Settings settings, String sid) {
        fapi.migrate.ServerMigration.ChainPoint need =
                fapi.migrate.ServerMigration.pendingChainCheck(settings.getDbDir(), settings.getMainFid(), sid);
        if (need == null) return null;
        Object es = settings.getClient(data.feipData.ServiceType.ES);
        try {
            if (es instanceof co.elastic.clients.elasticsearch.ElasticsearchClient esClient) {
                data.fchData.Block best = utils.EsUtils.getBestBlock(esClient);
                long have = best == null || best.getHeight() == null ? 0 : best.getHeight();
                if (have < need.height()) {
                    return "This service was imported with balances at block " + need.height()
                            + ", but this host's chain index is at " + (have == 0 ? "no block" : "block " + have) + ".\n"
                            + "Let FchParser and FeipParser finish catching up, then start again. Starting earlier would"
                            + " be read as a chain rollback and reverse recent recharges.";
                }
                log.info("Imported service: chain index at {} has reached the exported height {}", have, need.height());
            }
            fapi.migrate.ServerMigration.clearChainCheck(settings.getDbDir(), settings.getMainFid(), sid);
            return null;
        } catch (Exception e) {
            return "Cannot read this host's chain height to check the imported service: " + e.getMessage();
        }
    }

    private static void initializeExternalServices(Settings settings,
                                                   byte[] symkey, Configure configure) {
        // 初始化模块
        Starter.initiateOrExit(settings, () -> settings.initiateServer(settings.getSid(), symkey, configure, null));
    }
    
    private static FudpNode createAndStartFudpNode(Settings settings, Service service, FapiServer server) 
            throws IOException {
        byte[] privateKey = settings.decryptPrikey();
        if (privateKey == null) {
            log.error("Failed to decrypt private key");
            return null;
        }
        
        // 从服务配置中提取端口
        int port = extractPortFromService(service);
        
        // 创建 NodeConfig
        NodeConfig nodeConfig = new NodeConfig();
        nodeConfig.setPort(port);
        nodeConfig.setDataDir("fudp_data/" + settings.getMainFid());
        // MTU-safe packet size from NodeConfig; see bootstrapClient.
        nodeConfig.setSocketBufferSize(4 * 1024 * 1024);
        nodeConfig.setPongDataProvider(server::buildAdvertiseData);
        
        // 创建并启动 FudpNode
        FudpNode fudpNode;
        try {
            fudpNode = new FudpNode(privateKey, nodeConfig);
            fudpNode.setEventListener(server);
            fudpNode.start();
        } catch (BindException e) {
            log.error("Port {} is already in use", port);
            throw e;
        }

        // A CALL relay also takes FUDP over TCP (FUDP8), for networks that drop UDP
        // replies from abroad (VOICE_SPEC §11.1); clients fall back to it on their own.
        // -Dfapi.tcpPort picks the port, the UDP one by default; 0 turns it off.
        if (server.getComponent("CALL") != null) {
            int tcpPort = Integer.getInteger("fapi.tcpPort", port);
            if (tcpPort > 0) {
                try {
                    fudpNode.getProtocol().tcp().listen(tcpPort);
                    log.info("FUDP over TCP on port {}", tcpPort);
                } catch (IOException e) {
                    log.warn("Could not listen for FUDP over TCP on port {}: {}", tcpPort, e.getMessage());
                }
            }
        }

        return fudpNode;
    }
    
    private static int extractPortFromService(Service service) {
        if (service == null || service.getApiUrl() == null) {
            return FapiDefaults.DEFAULT_FAPI_PORT;
        }
        return FapiDefaults.getPort(service.getApiUrl());
    }
    
    /**
     * 配置余额管理监听（使用 FapiServer 内置的 FapiBalanceManager）
     */
    private static void setupBalanceListener(FudpNode fudpNode, FapiServer server) {
        FapiBalanceManager balanceManager = server.getBalanceManager();
        if (balanceManager != null) {
            fudpNode.addMeterListener(record -> {
                FapiBalanceManager.ChargeResult result = balanceManager.checkAndCharge(record);
                if (result.getCode() == FapiBalanceManager.ResultCode.CREDIT_EXCEEDED ||
                    result.getCode() == FapiBalanceManager.ResultCode.INVALID_AMOUNT ||
                    result.getCode() == FapiBalanceManager.ResultCode.INVALID_KEY) {
                    log.warn("Charge rejected for peer {}: {}", record.getPeerId(), result.getCode());
                }
            });
            log.info("Balance metering listener configured");
        } else {
            log.warn("FapiBalanceManager not available, metering disabled");
        }
    }
    
    private static Settings createClientSettings(Configure configure, String mainFid,
                                                 ServiceBootstrapStarter config, byte[] symkey) {
        Settings settings = new Settings(configure, config.getServiceName(), 
            config.getModules(), config.getSettingMap());
        settings.setMainFid(mainFid);
        settings.setSymkey(symkey);
        return settings;
    }
    
    /**
     * 合并组件类型（配置指定 + 链上声明的 components）
     */
    /** Components that need the local chain (Elasticsearch, NASA_RPC); a light server can't run them. */
    static final Set<String> CHAIN_COMPONENTS = Set.of(ApiGroupType.BASE_NO1_NRC7.toUpperCase());

    /**
     * The components to load. A full server merges the configured and declared ones, as before.
     * A light server (no ES) drops BASE, adds MAP when ROAD is there (ROAD delivers only to its
     * own MAP), and refuses to start with nothing left.
     *
     * @throws IllegalStateException when a light server has no component it can run
     */
    static String[] resolveComponentTypes(String[] configured, java.util.List<String> declared, boolean light) {
        String[] merged = mergeComponentTypes(configured, declared, !light);
        if (!light) return merged;
        Set<String> types = new LinkedHashSet<>();
        for (String t : merged) {
            if (CHAIN_COMPONENTS.contains(t)) {
                log.warn("Light server: skipping {}, which needs the local chain", t);
                continue;
            }
            types.add(t);
        }
        String road = ApiGroupType.ROAD_NO1_NRC7.toUpperCase();
        String map = ApiGroupType.MAP_NO1_NRC7.toUpperCase();
        if (types.contains(road) && !types.contains(map)) {
            log.warn("Light server: ROAD needs MAP on the same server; loading MAP too. Declare MAP in the Service.");
            types.add(map);
        }
        if (types.isEmpty()) {
            throw new IllegalStateException("A light server runs CALL, DISK, DOCK, ROAD or MAP, or a component "
                    + "registered by this server, but its Service declares none of them.");
        }
        return types.toArray(new String[0]);
    }

    private static String[] mergeComponentTypes(String[] configured, java.util.List<String> components) {
        return mergeComponentTypes(configured, components, true);
    }

    private static String[] mergeComponentTypes(String[] configured, java.util.List<String> components,
                                                boolean baseWhenEmpty) {
        Set<String> types = new LinkedHashSet<>();
        if (configured != null) {
            for (String t : configured) {
                types.add(t.toUpperCase());
            }
        }
        if (components != null) {
            for (String t : components) {
                if (ComponentRegistry.isComponent(t)) {
                    types.add(t.toUpperCase());
                }
            }
        }
        // 确保至少包含 BASE
        if (types.isEmpty() && baseWhenEmpty) {
            types.add(ApiGroupType.BASE_NO1_NRC7);
        }
        return types.toArray(new String[0]);
    }
}
